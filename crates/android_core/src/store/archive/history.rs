//! Local-only daily generations live under noBackupFilesDir. Authenticate each
//! name and owner independently of the vault body before rotating anything.
use super::*;
use std::os::unix::fs::DirBuilderExt;

const EVERY: u64 = 86_400;
const KEEP: usize = 7;

#[derive(uniffi::Record)]
pub struct DeviceBackup {
    /// Zero is the separate, never-pruned pre-restore slot.
    pub created_seconds: u64,
    pub verified: bool,
}

fn directory(v: &Vault, create: bool) -> Result<Option<PathBuf>, VaultError> {
    let dir = v.path.with_extension("history");
    match fs::symlink_metadata(&dir) {
        Ok(m) if m.is_dir() => (),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            if !create {
                return Ok(None);
            }
            fs::DirBuilder::new()
                .mode(0o700)
                .create(&dir)
                .map_err(|_| Write)?;
        }
        _ => return Err(Write),
    }
    Ok(Some(dir))
}

fn name(seconds: u64) -> String {
    format!("auto-{seconds}.slah")
}

fn dates(dir: &Path) -> Result<Vec<u64>, VaultError> {
    let mut result = Vec::new();
    for entry in fs::read_dir(dir).map_err(|_| Locked)? {
        let file = entry.map_err(|_| Locked)?.file_name();
        let Some(text) = file.to_str() else {
            continue;
        };
        let Some(seconds) = text
            .strip_prefix("auto-")
            .and_then(|s| s.strip_suffix(".slah"))
            .and_then(|s| s.parse::<u64>().ok())
        else {
            continue;
        };
        if seconds != 0 && seconds <= 253_402_300_799 && text == name(seconds) {
            result.push(seconds);
            // Refuse unbounded scans in a damaged directory rather than guessing ownership.
            if result.len() > 32 {
                return Err(Locked);
            }
        }
    }
    result.sort_unstable_by(|a, b| b.cmp(a));
    Ok(result)
}

fn label(v: &Vault, seconds: u64) -> Vec<u8> {
    [
        b"android-auto-v1:".as_slice(),
        &v.header,
        &seconds.to_be_bytes(),
    ]
    .concat()
}

fn open(v: &Vault, dir: &Path, seconds: u64) -> Result<(Vec<u8>, Data), VaultError> {
    let bytes = read_file(&dir.join(name(seconds)))?;
    if bytes.len() < 40 {
        return Err(Locked);
    }
    let (nonce, sealed) = bytes.split_at(24);
    let raw = XChaCha20Poly1305::new((&*v.key).into())
        .decrypt(
            XNonce::from_slice(nonce),
            Payload {
                msg: sealed,
                aad: &label(v, seconds),
            },
        )
        .map_err(|_| Locked)?;
    drop(bytes);
    let data = authenticated(v, &raw)?;
    Ok((raw, data))
}

pub(super) fn migrate(old: &Vault, next: &Vault) -> Result<(), VaultError> {
    let Some(src) = directory(old, false)? else {
        return Ok(());
    };
    let dst = directory(next, true)?.ok_or(Write)?;
    for seconds in dates(&src)? {
        let (_, data) = open(old, &src, seconds)?;
        let raw = seal_candidate(next, &data)?;
        write_copy(next, &dst, seconds, &raw)?;
    }
    Ok(())
}

fn write_copy(v: &Vault, dir: &Path, seconds: u64, raw: &[u8]) -> Result<fs::File, VaultError> {
    if raw.len() > LIMIT - 40 {
        return Err(Write);
    }
    let nonce = random::<24>()?;
    let sealed = XChaCha20Poly1305::new((&*v.key).into())
        .encrypt(
            (&nonce).into(),
            Payload {
                msg: raw,
                aad: &label(v, seconds),
            },
        )
        .map_err(|_| Write)?;
    let mut temp = tempfile::NamedTempFile::new_in(dir).map_err(|_| Write)?;
    temp.write_all(&nonce)
        .and_then(|_| temp.write_all(&sealed))
        .and_then(|_| temp.as_file().sync_all())
        .map_err(|_| Write)?;
    drop(sealed);
    temp.persist_noclobber(dir.join(name(seconds)))
        .map_err(|_| Write)?;
    let handle = fs::File::open(dir).map_err(|_| Write)?;
    handle.sync_all().map_err(|_| Write)?;
    if open(v, dir, seconds)?.0 != raw {
        return Err(Write);
    }

    Ok(handle)
}

fn snapshot(v: &Vault, seconds: u64) -> Result<bool, VaultError> {
    if seconds == 0 || seconds > 253_402_300_799 {
        return Err(Invalid);
    }
    let dir = directory(v, true)?.ok_or(Write)?;
    let existing = dates(&dir)?;
    if existing
        .iter()
        .take_while(|d| seconds.saturating_sub(**d) < EVERY)
        .any(|d| open(v, &dir, *d).is_ok())
    {
        return Ok(false);
    }
    let raw = read_file(&v.path)?;
    authenticated(v, &raw)?;
    let handle = write_copy(v, &dir, seconds, &raw)?;
    drop(raw);
    // The new copy is already durable. No older file could be pruned yet.
    if existing.len() < KEEP {
        return Ok(true);
    }

    // External documents and the mandatory rollback file are outside this namespace.
    // Preserve unknown, malformed, linked and foreign-key copies.
    let mut verified = 1;
    for stamp in existing {
        if open(v, &dir, stamp).is_err() {
            continue;
        }
        verified += 1;
        if verified > KEEP {
            fs::remove_file(dir.join(name(stamp))).map_err(|_| Write)?;
        }
    }
    handle.sync_all().map_err(|_| Write)?;
    Ok(true)
}

#[uniffi::export]
pub fn snapshot_if_due() -> Result<bool, VaultError> {
    let guard = VAULT.lock().map_err(|_| Locked)?;
    snapshot(guard.as_ref().ok_or(Locked)?, now()?)
}

#[uniffi::export]
pub fn device_backups() -> Result<Vec<DeviceBackup>, VaultError> {
    let guard = VAULT.lock().map_err(|_| Locked)?;
    list(guard.as_ref().ok_or(Locked)?)
}

fn list(v: &Vault) -> Result<Vec<DeviceBackup>, VaultError> {
    let mut out = vec![];
    let path = safety_path(v);
    if fs::symlink_metadata(&path).is_ok() {
        out.push(DeviceBackup {
            created_seconds: 0,
            verified: read_file(&path).and_then(|b| authenticated(v, &b)).is_ok(),
        });
    }
    if let Some(dir) = directory(v, false)? {
        for seconds in dates(&dir)? {
            out.push(DeviceBackup {
                created_seconds: seconds,
                verified: open(v, &dir, seconds).is_ok(),
            });
        }
    }
    Ok(out)
}

#[uniffi::export]
pub fn inspect_device_backup(created_seconds: u64) -> Result<Arc<ArchiveReview>, VaultError> {
    if created_seconds == 0 {
        return inspect_safety_copy();
    }
    let guard = VAULT.lock().map_err(|_| Locked)?;
    let v = guard.as_ref().ok_or(Locked)?;
    let dir = directory(v, false)?.ok_or(Locked)?;
    let (_, previous) = open(v, &dir, created_seconds)?;
    review(v, Destination::capture(v)?, previous, created_seconds, 0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn daily_rotation_keeps_seven_and_never_prunes_rollback_or_unowned_data() {
        let (_root, v) = super::super::tests::fixture();
        let original = read_file(&v.path).unwrap();
        safety_copy(&v, &original).unwrap();
        let dir = directory(&v, true).unwrap().unwrap();
        let unrelated = dir.join("manual.slbackup");
        fs::write(&unrelated, b"unrelated").unwrap();
        fs::write(dir.join(name(2)), b"corrupt").unwrap();
        std::os::unix::fs::symlink(&unrelated, dir.join(name(3))).unwrap();
        for n in 1..=9 {
            assert!(snapshot(&v, n * EVERY).unwrap());
            assert!(!snapshot(&v, n * EVERY + EVERY - 1).unwrap());
        }
        let status = list(&v).unwrap();
        assert_eq!(status.iter().filter(|item| item.verified).count(), KEEP + 1);
        assert_eq!(status.iter().filter(|item| !item.verified).count(), 2);
        assert_eq!(status[0].created_seconds, 0);
        assert_eq!(open(&v, &dir, 3 * EVERY).unwrap().0, original);
        assert!(!dir.join(name(2 * EVERY)).exists());
        assert_eq!(read_file(&safety_path(&v)).unwrap(), original);
        assert_eq!(read_file(&unrelated).unwrap(), b"unrelated");
        assert_eq!(read_file(&dir.join(name(2))).unwrap(), b"corrupt");
        assert!(dir.join(name(3)).is_symlink());
    }

    #[test]
    fn renamed_and_wrong_key_copies_fail_closed_and_failed_writes_do_not_prune() {
        let (_root, v) = super::super::tests::fixture();
        for n in 1..=7 {
            snapshot(&v, n * EVERY).unwrap();
        }
        let dir = directory(&v, false).unwrap().unwrap();
        let original = read_file(&dir.join(name(EVERY))).unwrap();
        fs::write(dir.join(name(8 * EVERY)), &original).unwrap();
        assert!(open(&v, &dir, 8 * EVERY).is_err());
        assert!(snapshot(&v, 8 * EVERY).is_err());
        assert_eq!(read_file(&dir.join(name(EVERY))).unwrap(), original);
        assert_eq!(
            list(&v)
                .unwrap()
                .iter()
                .filter(|copy| copy.verified)
                .count(),
            KEEP
        );
        let other = Vault {
            path: v.path,
            header: v.header,
            key: Zeroizing::new([99; 32]),
        };
        assert!(open(&other, &dir, EVERY).is_err());
    }
    #[test]
    fn resealing_daily_history_preserves_dates_but_not_keys() {
        let (_root, old) = super::super::tests::fixture();
        let (_other, mut next) = super::super::tests::fixture();
        next.header[12] ^= 1;
        next.key[0] ^= 1;
        for stamp in [EVERY, EVERY * 3] {
            snapshot(&old, stamp).unwrap();
        }
        migrate(&old, &next).unwrap();
        let old_dir = directory(&old, false).unwrap().unwrap();
        let new_dir = directory(&next, false).unwrap().unwrap();
        assert_eq!(dates(&old_dir).unwrap(), dates(&new_dir).unwrap());
        for stamp in [EVERY, EVERY * 3] {
            assert!(open(&old, &new_dir, stamp).is_err());
            assert!(open(&next, &old_dir, stamp).is_err());
            let (_, before) = open(&old, &old_dir, stamp).unwrap();
            let (_, after) = open(&next, &new_dir, stamp).unwrap();
            assert!(before == after);
        }
    }
}
