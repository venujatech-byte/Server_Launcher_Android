//! Shared bounded reads and private, durable replacement for vault files.
use super::*;
use std::io::Read;
use std::os::unix::fs::OpenOptionsExt;
use std::path::Path;

pub(super) const LIMIT: usize = 16 * 1024 * 1024;

fn open(path: &Path) -> Result<(fs::File, usize), VaultError> {
    let file = fs::OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(path)
        .map_err(|_| Locked)?;
    let metadata = file.metadata().map_err(|_| Locked)?;
    if !metadata.is_file() || metadata.len() > LIMIT as u64 {
        return Err(Locked);
    }
    Ok((file, metadata.len() as usize))
}

// The startup router needs a format discriminator, not the encrypted body.
pub(super) fn read_header(path: &Path, expected: &[u8]) -> Result<[u8; HEADER], VaultError> {
    let (mut file, len) = open(path)?;
    let mut header = [0; HEADER];
    file.read_exact(&mut header).map_err(|_| Locked)?;
    if len < HEADER + 24 + 16 || !header.starts_with(expected) {
        return Err(Locked);
    }
    Ok(header)
}

pub(super) fn read_file(path: &Path) -> Result<Vec<u8>, VaultError> {
    read_bounded(path, LIMIT)
}

pub(super) fn read_bounded(path: &Path, limit: usize) -> Result<Vec<u8>, VaultError> {
    let (file, len) = open(path)?;
    if len > limit {
        return Err(Locked);
    }
    let mut bytes = Vec::with_capacity(len + 1);
    file.take(len as u64 + 1)
        .read_to_end(&mut bytes)
        .map_err(|_| Locked)?;
    if bytes.len() != len {
        return Err(Locked);
    }
    Ok(bytes)
}

pub(super) fn atomic_file(path: &Path, bytes: &[u8]) -> Result<(), VaultError> {
    let dir = path.parent().ok_or(Write)?;
    let mut file = tempfile::NamedTempFile::new_in(dir).map_err(|_| Write)?;
    file.write_all(bytes)
        .and_then(|_| file.as_file().sync_all())
        .map_err(|_| Write)?;
    file.persist(path).map_err(|_| Write)?;
    fs::File::open(dir)
        .and_then(|f| f.sync_all())
        .map_err(|_| Write)
}
