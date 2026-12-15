//! One authoritative, device-bound generation. Initial activation promotes a
//! complete private directory with one rename. If it exists, no SLA1 open or
//! create path is allowed, including during recovery or after interrupted I/O.
use super::*;
use archive::{atomic_file, authenticated, read_file, seal_candidate};
use std::path::Path;
use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};

mod slots;
use slots::{Factor, Slots};
#[cfg(test)]
mod tests;

const PROTECTED: &[u8; 4] = b"SLA\x02";
const REVIEW: Duration = Duration::from_secs(180);
static BASE: OnceLock<PathBuf> = OnceLock::new();

fn base() -> Result<&'static Path, VaultError> {
    BASE.get().map(PathBuf::as_path).ok_or(Locked)
}

// Called only with Storage and context.noBackupFilesDir/vault, before opening.
// Never accept a path from a document, URL or passphrase operation.
#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_serverlauncher_data_VaultProtection_bind(
    mut env: JNIEnv,
    _this: JObject,
    storage: JObject,
    path: JString,
) -> jni::sys::jboolean {
    let mut bind = || -> Option<()> {
        let path = PathBuf::from(String::from(env.get_string(&path).ok()?));
        if !path.is_absolute() || path.file_name()?.to_str()? != "vault" {
            return None;
        }
        if BASE.get_or_init(|| path.clone()) != &path {
            return None;
        }
        crate::gate::register(&env, &storage)
    };
    bind().is_some().into()
}

fn directory(path: &Path) -> PathBuf {
    path.with_extension("protected")
}

fn exists(path: &Path) -> Result<bool, VaultError> {
    match fs::symlink_metadata(path) {
        Ok(_) => Ok(true),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(false),
        _ => Err(Locked),
    }
}

pub(super) fn enabled_at(path: &Path) -> Result<bool, VaultError> {
    if BASE.get().is_some_and(|bound| bound != path) {
        return Err(Locked);
    }
    if exists(&directory(path))? {
        Snapshot::protected(path)?;
        return Ok(true);
    }
    if exists(path)? {
        Snapshot::legacy(path)?;
    } else {
        // A lost active file with surviving history is not a new installation.
        for suffix in ["history", "pre-restore", "bak.1"] {
            if exists(&path.with_extension(suffix))? {
                return Err(Locked);
            }
        }
    }
    Ok(false)
}

#[uniffi::export]
pub fn vault_protection_enabled() -> Result<bool, VaultError> {
    let _guard = VAULT.lock().map_err(|_| Locked)?;
    enabled_at(base()?)
}

#[derive(PartialEq)]
struct Snapshot {
    path: PathBuf,
    raw: Vec<u8>,
    slots: Option<Slots>,
}

impl Snapshot {
    fn legacy(path: &Path) -> Result<Self, VaultError> {
        let raw = read_file(path)?;
        if raw.len() < HEADER + 40 || !raw.starts_with(MAGIC) {
            return Err(Locked);
        }
        Ok(Self {
            path: path.to_owned(),
            raw,
            slots: None,
        })
    }

    fn protected(base: &Path) -> Result<Self, VaultError> {
        let dir = directory(base);
        if !fs::symlink_metadata(&dir).is_ok_and(|m| m.is_dir()) {
            return Err(Locked);
        }
        let path = dir.join("vault");
        let raw = read_file(&path)?;
        if raw.len() < HEADER + 40 || !raw.starts_with(PROTECTED) {
            return Err(Locked);
        }
        let slots = Slots::parse(&read_file(&dir.join("slots"))?)?;
        Ok(Self {
            path,
            raw,
            slots: Some(slots),
        })
    }

    fn header(&self) -> Result<[u8; HEADER], VaultError> {
        self.raw
            .get(..HEADER)
            .ok_or(Locked)?
            .try_into()
            .map_err(|_| Locked)
    }

    fn verify(&self, v: &Vault) -> Result<(), VaultError> {
        if self.path != v.path {
            return Err(Locked);
        }
        if let Some(slots) = &self.slots {
            slots.authenticate(&v.header, &v.key)?;
        }
        authenticated(v, &self.raw)?;
        Ok(())
    }

    fn unlock(&self, factor: Factor, value: &[u8]) -> Result<(Vault, Key), VaultError> {
        let header = self.header()?;
        let secret = slots::device(&header)?;
        let key = self
            .slots
            .as_ref()
            .ok_or(Locked)?
            .open(&header, &secret, factor, value)?;
        let v = Vault {
            path: self.path.clone(),
            header,
            key,
        };
        authenticated(&v, &self.raw)?;
        Ok((v, secret))
    }

    fn recheck(&self, path: &Path) -> Result<(), VaultError> {
        if self.slots.is_some() {
            if *self != Self::protected(path)? {
                return Err(Invalid);
            }
        } else if exists(&directory(path))? || *self != Self::legacy(path)? {
            return Err(Invalid);
        }
        Ok(())
    }
}

#[uniffi::export]
pub fn unlock_protected_vault(password: Vec<u8>) -> Result<(), VaultError> {
    let password = Zeroizing::new(password);
    let epoch = vault_epoch();
    let snapshot = Snapshot::protected(base()?)?;
    let (v, _) = snapshot.unlock(Factor::Password, &password)?;
    let mut guard = VAULT.lock().map_err(|_| Locked)?;
    if epoch != vault_epoch() || guard.is_some() {
        return Err(Locked);
    }
    snapshot.recheck(base()?)?;
    retire_vault(&mut guard, &ROUTES, &PROJECTS, &VAULT_EPOCH);
    *guard = Some(v);
    Ok(())
}

// Covers content, workspace, session and slot changes during the KDF and the
// offline recovery review. An already-consumed grant cannot be retried.
struct Lease {
    epoch: u64,
    routes: RouteLease,
    source: Snapshot,
    recovering: bool,
}

impl Lease {
    fn capture(recovering: bool, protected: bool) -> Result<Self, VaultError> {
        let guard = VAULT.lock().map_err(|_| Locked)?;
        let path = base()?;
        let source = if protected {
            Snapshot::protected(path)?
        } else {
            if exists(&directory(path))? {
                return Err(Locked);
            }
            Snapshot::legacy(path)?
        };
        if recovering {
            if guard.is_some() || !protected {
                return Err(Locked);
            }
        } else {
            let v = guard.as_ref().ok_or(Locked)?;
            source.verify(v)?;
            if !matches!(
                authenticated(v, &source.raw)?.active.as_str(),
                "phone" | "termux"
            ) {
                return Err(Invalid);
            }
        }
        if ROUTES.borrow().is_some() {
            return Err(Invalid);
        }
        Ok(Self {
            epoch: vault_epoch(),
            routes: ROUTES.subscribe(),
            source,
            recovering,
        })
    }

    fn check(&self, guard: &Option<Vault>) -> Result<(), VaultError> {
        if self.epoch != vault_epoch()
            || self.routes.has_changed().unwrap_or(true)
            || self.recovering != guard.is_none()
        {
            return Err(Invalid);
        }
        self.source.recheck(base()?)?;
        if let Some(v) = guard {
            self.source.verify(v)?;
        }
        Ok(())
    }

    fn replace(
        self,
        v: Vault,
        slots: Slots,
        reviewed: Option<Instant>,
    ) -> Result<ProtectionStatus, VaultError> {
        let mut guard = VAULT.lock().map_err(|_| Locked)?;
        self.check(&guard)?;
        self.source.verify(&v)?;
        slots.authenticate(&v.header, &v.key)?;
        if reviewed.is_some_and(|t| t.elapsed() >= REVIEW) {
            return Err(Invalid);
        }
        let path = v.path.with_file_name("slots");
        let status = if atomic_file(&path, &slots.0).is_ok()
            && Snapshot::protected(base()?).is_ok_and(|current| {
                current.raw == self.source.raw
                    && current.slots.as_ref() == Some(&slots)
                    && current.verify(&v).is_ok()
            }) {
            ProtectionStatus::Updated
        } else {
            // Never retry with old credentials or roll back to a weaker grant
            // after an ambiguous write. Require a fresh full unlock.
            ProtectionStatus::CheckRequired
        };
        retire_vault(&mut guard, &ROUTES, &PROJECTS, &VAULT_EPOCH);
        Ok(status)
    }
}

#[derive(Debug, PartialEq, Eq, uniffi::Enum)]
pub enum ProtectionStatus {
    Updated,
    CheckRequired,
}

// The private stage is created only after the user has confirmed the generated
// key. Nothing in it is reachable through the live storage path before rename.
fn activate(
    old: &Vault,
    raw: &[u8],
    slots: Slots,
    mut next: Vault,
) -> Result<ProtectionStatus, VaultError> {
    let parent = old.path.parent().ok_or(Write)?;
    let target = directory(&old.path);
    if exists(&target)? {
        return Err(Invalid);
    }
    let dir = tempfile::tempdir_in(parent).map_err(|_| Write)?;
    next.path = dir.path().join("vault");
    let encrypted = seal_candidate(&next, &authenticated(old, raw)?)?;
    atomic_file(&next.path, &encrypted)?;
    slots.authenticate(&next.header, &next.key)?;
    let slot_path = dir.path().join("slots");
    atomic_file(&slot_path, &slots.0)?;
    if Slots::parse(&read_file(&slot_path)?)? != slots {
        return Err(Write);
    }
    archive::migrate_history(old, &next)?;
    fs::File::open(dir.path())
        .and_then(|f| f.sync_all())
        .map_err(|_| Write)?;
    if exists(&target)? || read_file(&old.path)? != raw {
        return Err(Invalid);
    }
    fs::rename(dir.path(), &target).map_err(|_| Write)?;
    let _ = dir.keep();
    next.path = target.join("vault");
    // Promotion is the commit point. The retired SLA1 path becomes a marker,
    // never an unprotected fallback, even if the SLA2 directory is later lost.
    let durable = fs::File::open(parent).and_then(|f| f.sync_all()).is_ok();
    let verified = Snapshot::protected(&old.path).is_ok_and(|installed| {
        installed.slots.as_ref() == Some(&slots)
            && installed.raw == encrypted
            && installed.verify(&next).is_ok()
    });
    if durable
        && verified
        && read_file(&old.path).is_ok_and(|bytes| bytes == raw)
        && atomic_file(&old.path, &next.header).is_ok()
        && read_file(&old.path).is_ok_and(|bytes| bytes == next.header)
    {
        Ok(ProtectionStatus::Updated)
    } else {
        Ok(ProtectionStatus::CheckRequired)
    }
}

struct Review {
    lease: Lease,
    header: [u8; HEADER],
    slots: Slots,
    display: Option<Zeroizing<Vec<u8>>>,
    issued: Instant,
}

#[derive(uniffi::Object)]
pub struct RecoveryReview {
    pending: Mutex<Option<Review>>,
}

#[uniffi::export]
impl RecoveryReview {
    pub fn reveal(&self) -> Result<Vec<u8>, VaultError> {
        let mut pending = self.pending.lock().map_err(|_| Locked)?;
        let review = pending.as_mut().ok_or(Invalid)?;
        if review.issued.elapsed() >= REVIEW || review.lease.epoch != vault_epoch() {
            pending.take();
            return Err(Invalid);
        }
        Ok(review.display.take().ok_or(Invalid)?.to_vec())
    }

    pub fn cancel(&self) {
        if let Ok(mut pending) = self.pending.lock() {
            pending.take();
        }
    }

    pub fn confirm(&self, entered: Vec<u8>) -> Result<ProtectionStatus, VaultError> {
        let entered = Zeroizing::new(entered);
        let review = self
            .pending
            .lock()
            .map_err(|_| Locked)?
            .take()
            .ok_or(Invalid)?;
        if review.display.is_some() || review.issued.elapsed() >= REVIEW {
            return Err(Invalid);
        }
        let code = slots::normalize(&entered)?;
        // Full re-entry has to open the exact new recovery slot, not merely
        // match an in-memory flag or printable checksum.
        let secret = slots::device(&review.header)?;
        let key = review
            .slots
            .open(&review.header, &secret, Factor::Recovery, &code)?;
        if review.issued.elapsed() >= REVIEW {
            return Err(Invalid);
        }
        let next = Vault {
            path: review.lease.source.path.clone(),
            header: review.header,
            key,
        };
        if review.lease.source.slots.is_some() {
            review
                .lease
                .replace(next, review.slots, Some(review.issued))
        } else {
            let mut guard = VAULT.lock().map_err(|_| Locked)?;
            review.lease.check(&guard)?;
            if review.issued.elapsed() >= REVIEW {
                return Err(Invalid);
            }
            let status = activate(
                guard.as_ref().ok_or(Locked)?,
                &review.lease.source.raw,
                review.slots,
                next,
            )?;
            retire_vault(&mut guard, &ROUTES, &PROJECTS, &VAULT_EPOCH);
            Ok(status)
        }
    }
}

#[uniffi::export]
pub fn prepare_vault_protection(
    password: Vec<u8>,
    replace_recovery: bool,
) -> Result<Arc<RecoveryReview>, VaultError> {
    let password = Zeroizing::new(password);
    let lease = Lease::capture(false, replace_recovery)?;
    let display = slots::generate()?;
    let (header, slots) = if replace_recovery {
        let (v, secret) = lease.source.unlock(Factor::Password, &password)?;
        let mut next = lease.source.slots.clone().ok_or(Locked)?;
        next.wrap(&v, &secret, Factor::Recovery, &display)?;
        (v.header, next)
    } else {
        let (header, secret) = slots::fresh()?;
        let v = Vault {
            path: lease.source.path.clone(),
            header,
            key: Zeroizing::new(random::<32>()?),
        };
        let next = Slots::create(&v, &secret, &password, &display)?;
        (header, next)
    };
    let guard = VAULT.lock().map_err(|_| Locked)?;
    lease.check(&guard)?;
    Ok(Arc::new(RecoveryReview {
        pending: Mutex::new(Some(Review {
            lease,
            header,
            slots,
            display: Some(display),
            issued: Instant::now(),
        })),
    }))
}

#[uniffi::export]
pub fn change_vault_passphrase(
    current: Vec<u8>,
    password: Vec<u8>,
    recovering: bool,
) -> Result<ProtectionStatus, VaultError> {
    let current = Zeroizing::new(current);
    let password = Zeroizing::new(password);
    let lease = Lease::capture(recovering, true)?;
    let (v, secret) = if recovering {
        let code = slots::normalize(&current)?;
        if slots::normalize(&password).is_ok_and(|proposed| proposed == code) {
            return Err(Invalid);
        }
        lease.source.unlock(Factor::Recovery, &code)?
    } else {
        if current == password {
            return Err(Invalid);
        }
        lease.source.unlock(Factor::Password, &current)?
    };
    let mut slots = lease.source.slots.clone().ok_or(Locked)?;
    slots.wrap(&v, &secret, Factor::Password, &password)?;
    lease.replace(v, slots, None)
}
