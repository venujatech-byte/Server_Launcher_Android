//! Only authenticated ciphertext crosses the document-picker boundary. Restore
//! approvals hold a sealed candidate and the exact old generation, never keys.
use super::*;
use std::io::Read;
use std::os::unix::fs::OpenOptionsExt;
use std::path::Path;
use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

mod history;
mod portable;
#[cfg(test)]
mod tests;

const LIMIT: usize = 16 * 1024 * 1024;
const EXPIRY: Duration = Duration::from_secs(180);

fn now() -> Result<u64, VaultError> {
    Ok(SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_err(|_| Invalid)?
        .as_secs())
}

fn verified_auth() -> Result<(), VaultError> {
    // Also check the Keystore's hardware-backed, short-lived auth window.
    let proof = Zeroizing::new(random::<32>()?);
    let label = "android-archive-auth-v1";
    let (iv, ct) = crate::gate::crypt(label, &[], &proof[..])?;
    if iv.len() != 12 || crate::gate::crypt(label, &iv, &ct)?.1[..] != proof[..] {
        return Err(Locked);
    }
    Ok(())
}

pub(super) fn read_file(path: &Path) -> Result<Vec<u8>, VaultError> {
    let file = fs::OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(path)
        .map_err(|_| Locked)?;
    let metadata = file.metadata().map_err(|_| Locked)?;
    if !metadata.is_file() || metadata.len() > LIMIT as u64 {
        return Err(Locked);
    }
    let mut bytes = Vec::new();
    file.take(LIMIT as u64 + 1)
        .read_to_end(&mut bytes)
        .map_err(|_| Locked)?;
    if bytes.len() > LIMIT || bytes.len() as u64 != metadata.len() {
        return Err(Locked);
    }
    Ok(bytes)
}

pub(super) fn authenticated(v: &Vault, bytes: &[u8]) -> Result<Data, VaultError> {
    let data = v.decode(bytes)?;
    if data.format_version != 2 {
        return Err(Locked);
    }
    Ok(data)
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

fn safety_path(v: &Vault) -> PathBuf {
    v.path.with_extension("pre-restore")
}

fn safety_copy(v: &Vault, expected: &[u8]) -> Result<(), VaultError> {
    let path = safety_path(v);
    authenticated(v, expected)?;
    match fs::symlink_metadata(&path) {
        Ok(_) => {
            authenticated(v, &read_file(&path)?)?;
        }
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => (),
        _ => return Err(Write),
    }
    if read_file(&v.path)? != expected {
        return Err(Invalid);
    }
    atomic_file(&path, expected)?;
    let verify = read_file(&path)?;
    authenticated(v, &verify)?;
    if verify != expected || read_file(&v.path)? != expected {
        return Err(Write);
    }
    Ok(())
}

pub(super) fn seal_candidate(v: &Vault, data: &Data) -> Result<Vec<u8>, VaultError> {
    // Reuse the active vault's writer, but only in an app-private staging directory.
    let dir = tempfile::tempdir_in(v.path.parent().ok_or(Write)?).map_err(|_| Write)?;
    let staging = Vault {
        path: dir.path().join("candidate"),
        key: v.key.clone(),
        header: v.header,
    };
    staging.write(data)?;
    let encrypted = read_file(&staging.path)?;
    let decoded = authenticated(v, &encrypted)?;
    if Zeroizing::new(serde_json::to_vec(&decoded).map_err(|_| Write)?)
        != Zeroizing::new(serde_json::to_vec(data).map_err(|_| Write)?)
    {
        return Err(Write);
    }
    Ok(encrypted)
}

#[derive(Clone, uniffi::Record)]
pub struct ArchiveSummary {
    pub created_seconds: u64,
    pub hosts: u32,
    pub projects: u32,
    pub notebooks: u32,
    pub credentials: u32,
    pub omitted_credentials: u32,
}

#[derive(Debug, PartialEq, Eq, uniffi::Enum)]
pub enum RestoreStatus {
    Restored,
    RolledBack,
    CheckRequired,
}

struct Destination {
    epoch: u64,
    route: RouteLease,
    previous: Vec<u8>,
}

impl Destination {
    fn capture(v: &Vault) -> Result<Self, VaultError> {
        let previous = read_file(&v.path)?;
        let active = authenticated(v, &previous)?.active;
        if !matches!(active.as_str(), "phone" | "termux") || ROUTES.borrow().is_some() {
            return Err(Invalid);
        }
        Ok(Self {
            epoch: vault_epoch(),
            route: ROUTES.subscribe(),
            previous,
        })
    }

    fn check(&self, v: &Vault) -> Result<(), VaultError> {
        if vault_epoch() != self.epoch
            || self.route.has_changed().unwrap_or(true)
            || read_file(&v.path)? != self.previous
        {
            return Err(Invalid);
        }
        Ok(())
    }
}

struct Pending {
    destination: Destination,
    encrypted: Vec<u8>,
    issued: Instant,
}

#[derive(uniffi::Object)]
pub struct ArchiveReview {
    summary: ArchiveSummary,
    pending: Mutex<Option<Pending>>,
}

// Project options travel with the stable project ID, never a name or a
// reusable TCP port. The same scope check applies to local and portable data.
fn validate_project_pages(data: &Data) -> Result<(), VaultError> {
    for (workspace, pages) in &data.android_notebooks {
        if let Some(options) = pages.get("projects")
            && !notebooks::valid_projects(data, workspace, options)
        {
            return Err(Invalid);
        }
    }
    Ok(())
}

fn review(
    v: &Vault,
    destination: Destination,
    mut data: Data,
    created: u64,
    omitted: u32,
) -> Result<Arc<ArchiveReview>, VaultError> {
    destination.check(v)?;
    validate_project_pages(&data)?;
    data.active = "phone".into();
    data.recent.clear();
    let mut credentials = 0;
    for e in &mut data.hosts {
        e.fingerprint = None;
        e.config.strict = true;
        let identity = e.identity()?;
        credentials += u32::from(identity.has_password || identity.public_key.is_some());
    }
    // Desktop endpoint trust must also be checked again, even for local history.
    for book in data.android_notebooks.values_mut() {
        book.remove("desktop");
    }
    let summary = ArchiveSummary {
        created_seconds: created,
        hosts: data.hosts.len() as u32,
        projects: data.servers.values().map(|list| list.len() as u32).sum(),
        notebooks: data
            .android_notebooks
            .values()
            .map(|book| book.len() as u32)
            .sum(),
        credentials,
        omitted_credentials: omitted,
    };
    let encrypted = seal_candidate(v, &data)?;
    Ok(Arc::new(ArchiveReview {
        summary,
        pending: Mutex::new(Some(Pending {
            destination,
            encrypted,
            issued: Instant::now(),
        })),
    }))
}

impl Pending {
    fn prepare(&self, v: &Vault) -> Result<(), VaultError> {
        if self.issued.elapsed() >= EXPIRY {
            return Err(Invalid);
        }
        self.destination.check(v)?;
        authenticated(v, &self.encrypted)?;
        safety_copy(v, &self.destination.previous)
    }

    // After the first rename, always require a fresh unlock, including uncertain I/O.
    fn install(&self, v: &Vault) -> RestoreStatus {
        let installed = atomic_file(&v.path, &self.encrypted).is_ok();
        let Ok(current) = read_file(&v.path) else {
            return RestoreStatus::CheckRequired;
        };
        if current == self.encrypted {
            if installed && authenticated(v, &current).is_ok() {
                return RestoreStatus::Restored;
            }
            if atomic_file(&v.path, &self.destination.previous).is_err() {
                return RestoreStatus::CheckRequired;
            }
        }
        if read_file(&v.path).is_ok_and(|bytes| {
            bytes == self.destination.previous && authenticated(v, &bytes).is_ok()
        }) {
            RestoreStatus::RolledBack
        } else {
            // Do not overwrite unknown data following external replacement.
            RestoreStatus::CheckRequired
        }
    }
}

#[uniffi::export]
impl ArchiveReview {
    pub fn summary(&self) -> ArchiveSummary {
        self.summary.clone()
    }

    pub fn cancel(&self) {
        if let Ok(mut pending) = self.pending.lock() {
            *pending = None;
        }
    }

    pub fn confirm(&self, phrase: String) -> Result<RestoreStatus, VaultError> {
        let pending = self
            .pending
            .lock()
            .map_err(|_| Locked)?
            .take()
            .ok_or(Invalid)?;
        if phrase != "RESTORE" {
            return Err(Invalid);
        }
        verified_auth()?;
        let mut guard = VAULT.lock().map_err(|_| Locked)?;
        let vault = guard.as_ref().ok_or(Locked)?;
        pending.prepare(vault)?;
        ROUTES.send_replace(None);
        PROJECTS.fetch_add(1, Ordering::AcqRel);
        let status = pending.install(vault);
        retire_vault(&mut guard, &ROUTES, &PROJECTS, &VAULT_EPOCH);
        Ok(status)
    }
}

#[uniffi::export]
pub fn export_archive(password: Vec<u8>, include_credentials: bool) -> Result<Vec<u8>, VaultError> {
    let password = Zeroizing::new(password);
    let epoch = vault_epoch();
    if include_credentials {
        verified_auth()?;
    }
    let (current, source) = {
        let guard = VAULT.lock().map_err(|_| Locked)?;
        let vault = guard.as_ref().ok_or(Locked)?;
        if vault_epoch() != epoch {
            return Err(Locked);
        }
        let bytes = read_file(&vault.path)?;
        (authenticated(vault, &bytes)?, bytes)
    };
    let doc = portable::capture(current, include_credentials)?;
    let encrypted = portable::seal(&doc, &password)?;
    let guard = VAULT.lock().map_err(|_| Locked)?;
    if epoch != vault_epoch() || read_file(&guard.as_ref().ok_or(Locked)?.path)? != source {
        return Err(Locked);
    }
    Ok(encrypted)
}

#[uniffi::export]
pub fn inspect_archive(
    bytes: Vec<u8>,
    password: Vec<u8>,
    import_credentials: bool,
) -> Result<Arc<ArchiveReview>, VaultError> {
    let password = Zeroizing::new(password);
    let destination = {
        let guard = VAULT.lock().map_err(|_| Locked)?;
        Destination::capture(guard.as_ref().ok_or(Locked)?)?
    };
    let mut doc = portable::open(&bytes, &password)?;
    if import_credentials {
        verified_auth()?;
    }
    let omitted = portable::rewrap(&mut doc.data, import_credentials)?;
    let guard = VAULT.lock().map_err(|_| Locked)?;
    review(
        guard.as_ref().ok_or(Locked)?,
        destination,
        doc.data,
        doc.created,
        omitted,
    )
}

#[uniffi::export]
pub fn inspect_safety_copy() -> Result<Arc<ArchiveReview>, VaultError> {
    let guard = VAULT.lock().map_err(|_| Locked)?;
    let vault = guard.as_ref().ok_or(Locked)?;
    let previous = authenticated(vault, &read_file(&safety_path(vault))?)?;
    review(vault, Destination::capture(vault)?, previous, 0, 0)
}

// The target is an unpublished, empty generation under noBackupFilesDir.
// Preserve the dates, authenticate every managed file and never move, prune
// or overwrite the source. A corrupt or linked managed copy blocks promotion.
pub(super) fn migrate_history(old: &Vault, next: &Vault) -> Result<(), VaultError> {
    let path = safety_path(old);
    match fs::symlink_metadata(&path) {
        Ok(_) => {
            let data = authenticated(old, &read_file(&path)?)?;
            let new = seal_candidate(next, &data)?;
            let target = safety_path(next);
            atomic_file(&target, &new)?;
            if read_file(&target)? != new {
                return Err(Write);
            }
        }
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => (),
        _ => return Err(Locked),
    }
    history::migrate(old, next)
}
