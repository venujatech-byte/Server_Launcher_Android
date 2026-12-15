//! Single, reviewed operations only. No shell fallback, recursive changes or forced replacement.
use super::*;

#[cfg(test)]
mod tests;

/// Guard common credential/trust locations and private upload staging names. This is an
/// accidental-exposure guard, not a replacement for SFTP server ACLs or account isolation.
pub(in crate::files) fn reviewed_path(folder: &str, name: &str, write: bool) -> Result<String> {
    let path = child(folder, name)?;
    if write
        && matches!(
            path.split('/').nth(1),
            Some("bin" | "boot" | "dev" | "etc" | "proc" | "run" | "sbin" | "sys" | "usr")
        )
    {
        return Err(Protected);
    }
    for part in path[1..].split('/') {
        let part = part.to_ascii_lowercase();
        if matches!(
            part.as_str(),
            ".ssh"
                | ".gnupg"
                | ".aws"
                | ".kube"
                | ".docker"
                | ".password-store"
                | ".git-credentials"
                | ".netrc"
                | ".npmrc"
                | ".pypirc"
                | ".env"
                | ".k5login"
                | "authorized_keys"
                | "authorized_keys2"
                | "known_hosts"
                | "known_hosts2"
                | "id_rsa"
                | "id_ed25519"
                | "id_dsa"
                | "id_ecdsa"
                | "shadow"
                | "gshadow"
                | "passwd"
                | "credentials"
                | "credentials.json"
                | "secrets.json"
                | "ssh_host_rsa_key"
                | "ssh_host_ecdsa_key"
                | "ssh_host_ed25519_key"
        ) || part.starts_with(".env.")
            || part.starts_with(".server-launcher-")
            || [".key", ".p12", ".pfx", ".kdbx", ".pem", ".jks", ".keystore"]
                .iter()
                .any(|suffix| part.ends_with(suffix))
        {
            return Err(Protected);
        }
    }
    Ok(path)
}

async fn text(client: RawSftpSession, folder: String, entry: RemoteEntry) -> Result<String> {
    if entry.size.is_none_or(|n| n > BLOCK as u64) {
        return Err(NotText);
    }
    let mut source = Transfer::download(client, folder, entry).await?;
    let mut content = Vec::new();
    loop {
        let mut block = source.next().await?;
        if block.is_empty() {
            break;
        }
        if content.len() + block.len() > BLOCK {
            return Err(NotText);
        }
        content.append(&mut block);
    }
    let value = String::from_utf8(content).map_err(|_| NotText)?;
    if value.chars().any(|c| (c.is_control() && !matches!(c, '\t'|'\n'|'\r')) ||
        matches!(c, '\u{061c}'|'\u{200e}'|'\u{200f}'|'\u{202a}'..='\u{202e}'|'\u{2066}'..='\u{2069}')) {
        return Err(NotText);
    }
    Ok(value)
}

fn editable(entry: &RemoteEntry) -> Result<u32> {
    if entry.kind != EntryKind::File {
        return Err(Invalid);
    }
    entry
        .permissions
        .filter(|mode| *mode <= 0o777)
        .ok_or(Protected)
}

async fn move_file(
    client: &RawSftpSession,
    folder: &str,
    entry: &RemoteEntry,
    destination: &str,
    name: &str,
) -> Result<()> {
    editable(entry)?;
    let old = reviewed_path(folder, &entry.name, true)?;
    let new = reviewed_path(destination, name, true)?;
    if old == new {
        return Err(Invalid);
    }
    check_folder(client, folder).await?;
    if folder != destination {
        check_folder(client, destination).await?;
    }
    require_absent(client, &new).await?;
    same_file(entry, &client.lstat(old.as_str()).await?.attrs)?;
    // Standard v3 RENAME requires an absent target. Never use the POSIX overwrite extension.
    client.rename(old, new.as_str()).await?;
    same_file(entry, &client.lstat(new).await?.attrs)
}

async fn restrict(
    client: RawSftpSession,
    folder: String,
    entry: RemoteEntry,
    mode: u32,
) -> Result<()> {
    let original = editable(&entry)?;
    // Removing read/write/execute grants only, not creating new ones or setting special bits.
    if mode == original || mode & !original != 0 || mode & 0o400 == 0 {
        return Err(Protected);
    }
    reviewed_path(&folder, &entry.name, true)?;
    let transfer = Transfer::download(client, folder, entry).await?;
    let Mode::Download(mut expected) = transfer.mode else {
        return Err(Invalid);
    };
    let mut attrs = FileAttributes::empty();
    attrs.permissions = Some(mode);
    // Operate on the reviewed handle rather than following a path again.
    transfer
        .client
        .fsetstat(transfer.handle.clone(), attrs)
        .await?;
    let observed = transfer.client.fstat(transfer.handle.clone()).await?.attrs;
    transfer.client.close(transfer.handle).await?;
    expected.permissions = Some(mode);
    same_file(&expected, &observed)
}

#[uniffi::export]
impl Session {
    pub async fn preview_remote_text(
        self: Arc<Self>,
        folder: String,
        entry: RemoteEntry,
    ) -> Result<String> {
        bounded(self.clone(), async move {
            text(open(&self).await?, folder, entry).await
        })
        .await
    }

    pub async fn move_remote_file(
        self: Arc<Self>,
        folder: String,
        entry: RemoteEntry,
        destination: String,
        name: String,
    ) -> Result<()> {
        bounded(self.clone(), async move {
            move_file(&open(&self).await?, &folder, &entry, &destination, &name).await
        })
        .await
    }

    pub async fn restrict_remote_permissions(
        self: Arc<Self>,
        folder: String,
        entry: RemoteEntry,
        mode: u32,
    ) -> Result<()> {
        bounded(self.clone(), async move {
            restrict(open(&self).await?, folder, entry, mode).await
        })
        .await
    }
}
