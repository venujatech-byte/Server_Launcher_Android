//! Bounded blocks cross UniFFI, never a whole file or a raw Android document URI.
use super::*;
use russh_sftp::protocol::{OpenFlags, SftpHandle};
use tokio::sync::Mutex;

mod actions;
mod upload_scope;
pub(super) use actions::reviewed_path;

const BLOCK: usize = 32 * 1024;

enum Mode {
    Download(RemoteEntry),
    Upload {
        folder: String,
        part: String,
        destination: String,
        size: Option<u64>,
    },
}

/// Exclusive lock covers the wire request and its acknowledged position together.
struct Transfer {
    client: RawSftpSession,
    handle: SftpHandle,
    offset: u64,
    interrupted: bool,
    mode: Mode,
}

fn same_file(entry: &RemoteEntry, attrs: &FileAttributes) -> Result<()> {
    if !attrs.is_regular() || &RemoteEntry::new(entry.name.clone(), attrs) != entry {
        return Err(Changed);
    }
    Ok(())
}

impl Transfer {
    async fn download(client: RawSftpSession, folder: String, entry: RemoteEntry) -> Result<Self> {
        if entry.kind != EntryKind::File {
            return Err(Invalid);
        }
        let path = reviewed_path(&folder, &entry.name, false)?;
        check_folder(&client, &folder).await?;
        same_file(&entry, &client.lstat(path.as_str()).await?.attrs)?;
        let handle = client
            .open(path, OpenFlags::READ, FileAttributes::empty())
            .await?
            .handle;
        same_file(&entry, &client.fstat(handle.clone()).await?.attrs)?;
        Ok(Self {
            client,
            handle,
            offset: 0,
            interrupted: false,
            mode: Mode::Download(entry),
        })
    }

    async fn next(&mut self) -> Result<Vec<u8>> {
        let Mode::Download(entry) = &self.mode else {
            return Err(Invalid);
        };
        let handle = self.handle.clone();
        match self
            .client
            .read(handle.clone(), self.offset, BLOCK as u32)
            .await
        {
            Err(Error::Status(s)) if s.status_code == StatusCode::Eof => {
                same_file(entry, &self.client.fstat(handle.clone()).await?.attrs)?;
                self.client.close(handle).await?;
                if entry.size.is_some_and(|n| n != self.offset) {
                    return Err(Changed);
                }
                Ok(Vec::new())
            }
            Ok(reply) if (1..=BLOCK).contains(&reply.data.len()) => {
                self.offset = self
                    .offset
                    .checked_add(reply.data.len() as u64)
                    .ok_or(Failed)?;
                if entry.size.is_some_and(|n| n < self.offset) {
                    return Err(Changed);
                }
                Ok(reply.data)
            }
            Ok(_) => Err(Failed),
            Err(e) => Err(e.into()),
        }
    }

    async fn upload(
        client: RawSftpSession,
        folder: String,
        name: &str,
        size: Option<u64>,
    ) -> Result<Self> {
        let destination = reviewed_path(&folder, name, true)?;
        check_folder(&client, &folder).await?;
        require_absent(&client, &destination).await?;
        let mut nonce = [0_u8; 16];
        getrandom::fill(&mut nonce).map_err(|_| Failed)?;
        let part = child(
            &folder,
            &format!(".server-launcher-{:032x}.part", u128::from_be_bytes(nonce)),
        )?;
        let mut attrs = FileAttributes::empty();
        attrs.permissions = Some(0o600);
        let flags = OpenFlags::CREATE | OpenFlags::WRITE | OpenFlags::EXCLUDE;
        let handle = client.open(part.as_str(), flags, attrs).await?.handle;
        let saved = client.fstat(handle.clone()).await?.attrs;
        if !saved.is_regular()
            || saved.size != Some(0)
            || saved.permissions.is_none_or(|m| m & 0o077 != 0)
        {
            return Err(Changed);
        }
        Ok(Self {
            client,
            handle,
            offset: 0,
            interrupted: false,
            mode: Mode::Upload {
                folder,
                part,
                destination,
                size,
            },
        })
    }

    async fn push(&mut self, bytes: Vec<u8>) -> Result<()> {
        let Mode::Upload { size, .. } = self.mode else {
            return Err(Invalid);
        };
        if self.interrupted {
            return Err(Changed);
        }
        // A cancelled or unacknowledged request cannot later be presented as a completed upload.
        self.interrupted = true;
        if !(1..=BLOCK).contains(&bytes.len()) {
            return Err(Invalid);
        }
        let end = self.offset.checked_add(bytes.len() as u64).ok_or(Failed)?;
        if size.is_some_and(|n| end > n) {
            return Err(Changed);
        }
        self.client
            .write(self.handle.clone(), self.offset, bytes)
            .await?;
        self.offset = end;
        self.interrupted = false;
        Ok(())
    }

    /// Only the reviewed destination can be published. Never use the POSIX overwrite extension.
    /// On disconnect a private .part file may remain; do not reconnect to clean up automatically.
    async fn finish(self, publish: bool) -> Result<()> {
        let Mode::Upload {
            folder,
            part,
            destination,
            size,
        } = self.mode
        else {
            return Err(Invalid);
        };
        check_folder(&self.client, &folder).await?;
        let attrs = self.client.fstat(self.handle.clone()).await?.attrs;
        if !attrs.is_regular() || attrs.permissions.is_none_or(|m| m & 0o077 != 0) {
            return Err(Changed);
        }
        self.client.close(self.handle).await?;
        let expected = RemoteEntry::new(part.clone(), &attrs);
        same_file(&expected, &self.client.lstat(part.as_str()).await?.attrs)?;
        if !publish
            || self.interrupted
            || attrs.size != Some(self.offset)
            || size.is_some_and(|n| n != self.offset)
        {
            self.client.remove(part).await?;
            return if publish { Err(Changed) } else { Ok(()) };
        }
        // An ordinary SFTP v3 RENAME also requires newpath not to exist on the server.
        require_absent(&self.client, &destination).await?;
        self.client.rename(part, destination).await?;
        Ok(())
    }
}

#[derive(uniffi::Object)]
pub struct RemoteTransfer {
    session: Arc<Session>,
    state: Mutex<Option<Transfer>>,
}

impl RemoteTransfer {
    fn new(session: Arc<Session>, transfer: Transfer) -> Arc<Self> {
        Arc::new(Self {
            session,
            state: Mutex::new(Some(transfer)),
        })
    }
}

#[uniffi::export]
impl Session {
    pub async fn begin_remote_download(
        self: Arc<Self>,
        folder: String,
        entry: RemoteEntry,
    ) -> Result<Arc<RemoteTransfer>> {
        bounded(self.clone(), async move {
            let transfer = Transfer::download(open(&self).await?, folder, entry).await?;
            Ok(RemoteTransfer::new(self, transfer))
        })
        .await
    }

    pub async fn begin_remote_upload(
        self: Arc<Self>,
        folder: String,
        name: String,
        size: Option<u64>,
    ) -> Result<Arc<RemoteTransfer>> {
        bounded(self.clone(), async move {
            let transfer = Transfer::upload(open(&self).await?, folder, &name, size).await?;
            Ok(RemoteTransfer::new(self, transfer))
        })
        .await
    }
}

#[uniffi::export]
impl RemoteTransfer {
    /// Empty means verified EOF only; an interrupted, changed or failed download is an error.
    pub async fn read_block(self: Arc<Self>) -> Result<Vec<u8>> {
        bounded(self.session.clone(), async move {
            let mut state = self.state.lock().await;
            let mut transfer = state.take().ok_or(Invalid)?;
            let result = transfer.next().await?;
            if !result.is_empty() {
                *state = Some(transfer);
            }
            Ok(result)
        })
        .await
    }

    pub async fn write_block(self: Arc<Self>, bytes: Vec<u8>) -> Result<()> {
        bounded(self.session.clone(), async move {
            let mut state = self.state.lock().await;
            let transfer = state.as_mut().ok_or(Invalid)?;
            transfer.push(bytes).await
        })
        .await
    }

    /// A one-shot finalizer. false discards the staged upload when its identity still matches.
    pub async fn end_upload(self: Arc<Self>, publish: bool) -> Result<()> {
        bounded(self.session.clone(), async move {
            let transfer = self.state.lock().await.take().ok_or(Invalid)?;
            transfer.finish(publish).await
        })
        .await
    }
}

#[cfg(test)]
mod tests;
