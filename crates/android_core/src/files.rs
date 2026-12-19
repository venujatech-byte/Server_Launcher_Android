//! Non-root SFTP over the already authenticated, pinned SSH session. No shell interpolation.
use crate::ssh::{Session, scoped};
use russh_sftp::{
    client::{RawSftpSession, error::Error},
    protocol::{FileAttributes, StatusCode},
};
use std::{collections::HashSet, sync::Arc, time::Duration};
use tokio::io::{AsyncRead, AsyncWrite};

use crate::channel;
#[cfg(test)]
mod tests;
mod transfer;

#[derive(Debug, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum RemoteFileError {
    #[error("Invalid or ambiguous path")]
    Invalid,
    #[error("Permission denied")]
    Permission,
    #[error("Entry not found")]
    Missing,
    #[error("Entry already exists")]
    Exists,
    #[error("Protected file or location")]
    Protected,
    #[error("Preview requires a small UTF-8 text file")]
    NotText,
    #[error("Remote entry has changed")]
    Changed,
    #[error("SFTP unavailable")]
    Unavailable,
    #[error("SFTP request timed out")]
    TimedOut,
    #[error("Incomplete SFTP request")]
    Failed,
}

use RemoteFileError::*;
type Result<T> = std::result::Result<T, RemoteFileError>;

impl From<Error> for RemoteFileError {
    fn from(err: Error) -> Self {
        match err {
            Error::Status(s) => match s.status_code {
                StatusCode::PermissionDenied => Permission,
                StatusCode::NoSuchFile => Missing,
                StatusCode::ConnectionLost
                | StatusCode::NoConnection
                | StatusCode::OpUnsupported => Unavailable,
                _ => Failed,
            },
            Error::Timeout => TimedOut,
            _ => Failed,
        }
    }
}

#[derive(Debug, PartialEq, Eq, uniffi::Enum)]
pub enum EntryKind {
    Directory,
    File,
    Link,
    Other,
}

#[derive(Debug, PartialEq, Eq, uniffi::Record)]
pub struct RemoteEntry {
    pub name: String,
    pub kind: EntryKind,
    pub size: Option<u64>,
    pub modified: Option<u32>,
    pub permissions: Option<u32>,
    pub owner: Option<u32>,
    pub group: Option<u32>,
}

impl RemoteEntry {
    fn new(name: String, attrs: &FileAttributes) -> Self {
        let kind = if attrs.is_dir() {
            EntryKind::Directory
        } else if attrs.is_regular() {
            EntryKind::File
        } else if attrs.is_symlink() {
            EntryKind::Link
        } else {
            EntryKind::Other
        };
        Self {
            name,
            kind,
            size: attrs.size,
            modified: attrs.mtime,
            permissions: attrs.permissions.map(|m| m & 0o7777),
            owner: attrs.uid,
            group: attrs.gid,
        }
    }
}

#[derive(Debug, uniffi::Record)]
pub struct RemoteDirectory {
    pub path: String,
    pub entries: Vec<RemoteEntry>,
    /// Includes unsupported names, duplicate names and directories larger than one bounded listing.
    pub partial: bool,
}

fn valid_name(name: &str) -> bool {
    !matches!(name, "." | "..")
        && name.len() <= 255
        && !name.trim().is_empty()
        && !name.contains(|c: char| {
            c.is_control()
                || matches!(c,
            '/' | '\\' | '\u{061c}' | '\u{200b}'..='\u{200f}' | '\u{2028}'..='\u{202e}' |
            '\u{2066}'..='\u{2069}' | '\u{feff}')
        })
}

fn valid_folder(path: &str) -> bool {
    path == "/"
        || (path.len() <= 4096 && path.starts_with('/') && path[1..].split('/').all(valid_name))
}

fn child(folder: &str, name: &str) -> Result<String> {
    if !valid_folder(folder) || !valid_name(name) {
        return Err(Invalid);
    }
    let path = format!("{}/{name}", folder.trim_end_matches('/'));
    (path.len() <= 4096).then_some(path).ok_or(Invalid)
}

// Also used with a synthetic revocation signal in the in-memory SFTP fixtures.
async fn wait_sftp<T>(
    owner_retired: impl Future<Output = ()>,
    work: impl Future<Output = Result<T>>,
) -> Result<T> {
    tokio::select! {
        biased;
        _ = owner_retired => Err(Unavailable),
        result = tokio::time::timeout(Duration::from_secs(20), work) => result.map_err(|_| TimedOut)?,
    }
}

async fn bounded<T: Send + 'static>(
    owner: Arc<Session>,
    work: impl Future<Output = Result<T>> + Send + 'static,
) -> Result<T> {
    scoped(async move { wait_sftp(owner.until_retired(), work).await })
        .await
        .map_err(|_| Failed)?
}

async fn init(
    stream: impl AsyncRead + AsyncWrite + Unpin + Send + 'static,
) -> Result<RawSftpSession> {
    // Raw API, rather than read_dir(), so a server cannot force us to buffer an unlimited listing.
    let client = RawSftpSession::new(stream);
    if client.init().await.map_err(|_| Unavailable)?.version != 3 {
        return Err(Unavailable);
    }
    Ok(client)
}

async fn open(session: &Arc<Session>) -> Result<RawSftpSession> {
    if !session.connected() {
        return Err(Unavailable);
    }
    let channel = session
        .handle
        .channel_open_session()
        .await
        .map_err(|_| Unavailable)?;
    if !session.connected() {
        return Err(Unavailable);
    }
    channel
        .request_subsystem(true, "sftp")
        .await
        .map_err(|_| Unavailable)?;
    let owner = session.clone();
    init(channel::LiveChannel(channel.into_stream(), move || {
        owner.connected()
    }))
    .await
}

async fn canonical(client: &RawSftpSession, path: &str) -> Result<String> {
    if !path.is_empty() && !valid_folder(path) {
        return Err(Invalid);
    }
    let mut result = client
        .realpath(if path.is_empty() { "." } else { path })
        .await?
        .files;
    let path = result
        .pop()
        .ok_or(Invalid)?
        .filename
        .into_string()
        .map_err(|_| Invalid)?;
    if !result.is_empty() || !valid_folder(&path) {
        return Err(Invalid);
    }
    Ok(path)
}

/// Reject a target that became a symlink to a different parent since the listing was reviewed.
async fn check_folder(client: &RawSftpSession, folder: &str) -> Result<()> {
    if canonical(client, folder).await? != folder {
        return Err(Changed);
    }
    Ok(())
}

async fn require_absent(client: &RawSftpSession, path: &str) -> Result<()> {
    match client.lstat(path).await {
        Ok(_) => Err(Exists),
        Err(Error::Status(s)) if s.status_code == StatusCode::NoSuchFile => Ok(()),
        Err(e) => Err(e.into()),
    }
}

const MAX_ENTRIES: usize = 2048;

async fn list(client: &RawSftpSession, requested: &str) -> Result<RemoteDirectory> {
    list_canonical(client, canonical(client, requested).await?).await
}

async fn reopen(client: &RawSftpSession, requested: &str) -> Result<RemoteDirectory> {
    if !valid_folder(requested) {
        return Err(Invalid);
    }
    // The prior visit supplied an exact canonical path. Never list an alias returned by REALPATH.
    check_folder(client, requested).await?;
    list_canonical(client, requested.to_owned()).await
}

async fn list_canonical(client: &RawSftpSession, path: String) -> Result<RemoteDirectory> {
    let handle = client.opendir(path.as_str()).await?.handle;
    let mut entries = Vec::new();
    let mut seen = HashSet::new();
    let mut partial = false;
    let mut eof = false;
    'read: for _ in 0..256 {
        let batch = match client.readdir(handle.clone()).await {
            Ok(batch) if !batch.files.is_empty() => batch,
            Ok(_) => break,
            Err(Error::Status(s)) if s.status_code == StatusCode::Eof => {
                eof = true;
                break;
            }
            Err(e) => return Err(e.into()),
        };
        for item in batch.files {
            let Ok(name) = item.filename.into_string() else {
                partial = true;
                continue;
            };
            if matches!(name.as_str(), "." | "..") {
                continue;
            }
            if child(&path, &name).is_err() || !seen.insert(name.clone()) {
                partial = true;
                continue;
            }
            if entries.len() >= MAX_ENTRIES {
                break 'read;
            }
            entries.push(RemoteEntry::new(name, &item.attrs));
        }
    }
    client.close(handle).await?;
    entries.sort_unstable_by(|a, b| {
        (a.kind != EntryKind::Directory, &a.name).cmp(&(b.kind != EntryKind::Directory, &b.name))
    });
    Ok(RemoteDirectory {
        path,
        entries,
        partial: partial || !eof,
    })
}

async fn mkdir(client: &RawSftpSession, folder: &str, name: &str) -> Result<()> {
    let path = transfer::reviewed_path(folder, name, true)?;
    check_folder(client, folder).await?;
    require_absent(client, &path).await?;
    let mut attrs = FileAttributes::empty();
    attrs.permissions = Some(0o700);
    client.mkdir(path, attrs).await?;
    Ok(())
}

#[uniffi::export]
impl Session {
    /// An empty path opens the authenticated user's SFTP home.
    pub async fn list_remote_directory(self: Arc<Self>, path: String) -> Result<RemoteDirectory> {
        bounded(self.clone(), async move {
            let client = open(&self).await?;
            list(&client, &path).await
        })
        .await
    }

    /// A new, read-only listing of the exact prior canonical folder on this SSH session.
    pub async fn reopen_remote_directory(self: Arc<Self>, path: String) -> Result<RemoteDirectory> {
        bounded(self.clone(), async move {
            let client = open(&self).await?;
            reopen(&client, &path).await
        })
        .await
    }

    pub async fn create_remote_folder(self: Arc<Self>, folder: String, name: String) -> Result<()> {
        bounded(self.clone(), async move {
            let client = open(&self).await?;
            mkdir(&client, &folder, &name).await
        })
        .await
    }
}
