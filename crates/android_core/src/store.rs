use chacha20poly1305::{
    KeyInit, XChaCha20Poly1305, XNonce,
    aead::{Aead, AeadInPlace, Payload},
};
use serde::{Deserialize, Serialize};
use std::sync::atomic::{AtomicU64, Ordering};
use std::{collections::BTreeMap, fs, io::Write, path::PathBuf, sync::Mutex};
use zeroize::Zeroizing;

mod archive;
mod files;
use files::{LIMIT, atomic_file, read_file};
mod kdf;
mod notebooks;
mod protection;

const MAGIC: &[u8] = b"SLA\x01";
const HEADER: usize = 4 + 12 + 48; // version, Keystore IV, wrapped 256-bit key with tag
type Key = Zeroizing<[u8; 32]>;
type Extra = BTreeMap<String, serde_json::Value>;
static VAULT: Mutex<Option<Vault>> = Mutex::new(None);
static VAULT_EPOCH: AtomicU64 = AtomicU64::new(0);

pub(crate) fn vault_epoch() -> u64 {
    VAULT_EPOCH.load(Ordering::Acquire)
}

// Called under the vault lock. Retire both authenticated connections and
// pending host reviews/imports, even if the same workspace is selected again.
fn revoke_routes(routes: &tokio::sync::watch::Sender<Option<String>>, epoch: &AtomicU64) {
    routes.send_replace(None);
    epoch.fetch_add(1, Ordering::AcqRel);
}

fn retire_vault(
    slot: &mut Option<Vault>,
    routes: &tokio::sync::watch::Sender<Option<String>>,
    projects: &AtomicU64,
    epoch: &AtomicU64,
) {
    revoke_routes(routes, epoch);
    projects.fetch_add(1, Ordering::AcqRel);
    // Dropping the sole Vault owner zeroizes its XChaCha20-Poly1305 key.
    drop(slot.take());
}

#[uniffi::export]
pub fn close_vault() {
    // A previous panic must not prevent key retirement. Keep the mutex poisoned
    // so subsequent reads/writes will still fail closed.
    let mut guard = VAULT
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    retire_vault(&mut guard, &ROUTES, &PROJECTS, &VAULT_EPOCH);
}

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum VaultError {
    #[error("Vault unavailable or corrupt")]
    Locked,
    #[error("Invalid host")]
    Invalid,
    #[error("Could not save vault")]
    Write,
}
use VaultError::*;

#[derive(PartialEq, Clone, Debug, Serialize, Deserialize, uniffi::Record)]
pub struct HostConfig {
    pub id: String,
    pub name: String,
    pub address: String,
    pub port: u16,
    pub user: String,
    pub directory: String,
    pub strict: bool,
    pub unlock: bool,
    pub keepalive: u16,
    pub password_auth: bool,
}

#[derive(PartialEq, Serialize, Deserialize)]
pub(crate) struct Entry {
    #[serde(flatten)]
    pub(crate) config: HostConfig,
    pub(crate) fingerprint: Option<String>,
    #[serde(default)]
    protected: Option<Protected>,
    #[serde(default)]
    pub(crate) key: Option<Zeroizing<Vec<u8>>>,
    #[serde(default)]
    pub(crate) password: Option<Zeroizing<String>>,
    #[serde(flatten)]
    extra: Extra,
}

#[derive(Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct SavedServer {
    pub name: String,
    pub port: u16,
    pub cwd: String,
    pub command: String,
}

// Preserve desktop and future fields in the vault without exposing them over UniFFI.
#[derive(PartialEq, Serialize, Deserialize)]
struct StoredServer {
    #[serde(default)]
    key: String,
    #[serde(flatten)]
    config: SavedServer,
    #[serde(flatten)]
    extra: Extra,
}

impl SavedServer {
    pub fn valid(&self) -> bool {
        !self.name.trim().is_empty()
            && self.name.len() <= 100
            && !self.name.contains(char::is_control)
            && self.port != 0
            && crate::termux::project_argv(self).is_some()
            && crate::termux::project_path(&self.cwd)
    }
}

fn set_server(
    data: &mut Data,
    workspace: String,
    port: u16,
    server: Option<SavedServer>,
) -> Result<(), VaultError> {
    if data.active != workspace {
        return Err(Invalid);
    }
    let remove_recent = port != 0 && server.as_ref().is_none_or(|item| item.port != port);
    let list = data.servers.entry(workspace).or_default();
    if let Some(value) = server {
        if !value.valid()
            || list
                .iter()
                .any(|s| s.config.port != port && s.config.port == value.port)
        {
            return Err(Invalid);
        }
        if port == 0 {
            if list.len() >= 64 {
                return Err(Invalid);
            }
            list.push(StoredServer {
                key: format!("{:032x}", u128::from_be_bytes(random()?)),
                config: value,
                extra: Extra::new(),
            });
        } else {
            let saved = list
                .iter_mut()
                .find(|s| s.config.port == port)
                .ok_or(Invalid)?;
            if saved.key.is_empty() {
                saved.key = format!("{:032x}", u128::from_be_bytes(random()?));
            }
            saved.config = value;
        }
    } else {
        let removed = list.remove(
            list.iter()
                .position(|s| s.config.port == port)
                .ok_or(Invalid)?,
        );
        if !removed.key.is_empty() && !list.iter().any(|item| item.key == removed.key) {
            notebooks::forget_project(data, &removed.key)?;
        }
    }
    if remove_recent {
        let old_id = format!("run_{}_{port}", data.active);
        data.recent.retain(|id| id != &old_id);
    }
    Ok(())
}

static PROJECTS: AtomicU64 = AtomicU64::new(0);

pub(crate) fn project_epoch() -> u64 {
    PROJECTS.load(Ordering::Acquire)
}

pub(crate) fn saved_project(workspace: &str, server: &SavedServer) -> Option<String> {
    let guard = VAULT.lock().ok()?;
    let data = guard.as_ref()?.read().ok()?;
    if data.active != workspace {
        return None;
    }
    let entries = data.servers.get(workspace)?;
    let key = &entries.iter().find(|s| s.config == *server)?.key;
    (entries.iter().filter(|s| s.key == *key).count() == 1).then(|| key.clone())
}

#[uniffi::export]
pub fn save_server(
    workspace: String,
    port: u16,
    server: Option<SavedServer>,
) -> Result<(), VaultError> {
    update(|data| {
        set_server(data, workspace, port, server)?;
        PROJECTS.fetch_add(1, Ordering::AcqRel);
        Ok(())
    })
}

#[uniffi::export]
pub fn local_running(port: u16) -> bool {
    std::net::TcpStream::connect_timeout(
        &([127, 0, 0, 1], port).into(),
        std::time::Duration::from_millis(250),
    )
    .is_ok()
}

#[test]
fn server_edit_retains_unmodeled_fields() {
    let mut data:Data = serde_json::from_str(r#"{"format_version":2,"hosts":[],"active":"phone","servers":{"phone":[{"name":"One","cwd":"one","port":8080,"command":"npm start","key":"original","future":{"flag":true}}]}}"#).unwrap();
    let mut edited = data.servers["phone"][0].config.clone();
    edited.name = "Two".into();
    set_server(&mut data, "phone".into(), 8080, Some(edited)).unwrap();
    let json = serde_json::to_value(data).unwrap();
    let project = &json["servers"]["phone"][0];
    assert_eq!(project["name"], "Two");
    assert_eq!(project["key"], "original");
    assert_eq!(project["future"]["flag"], true);
}

#[test]
fn server_scope() {
    let mut data: Data =
        serde_json::from_str(r#"{"format_version":1,"hosts":[],"active":"phone"}"#).unwrap();
    let mut item = SavedServer {
        name: "Docs".into(),
        cwd: "Projects/docs".into(),
        port: 8000,
        command: "npm start".into(),
    };
    assert!(set_server(&mut data, "termux".into(), 0, Some(item.clone())).is_err());
    set_server(&mut data, "phone".into(), 0, Some(item.clone())).unwrap();
    assert!(set_server(&mut data, "phone".into(), 0, Some(item.clone())).is_err());
    item.cwd = "../other".into();
    assert!(set_server(&mut data, "phone".into(), 8000, Some(item)).is_err());
    record(&mut data.recent, "run_phone_8000".into()).unwrap();
    set_server(&mut data, "phone".into(), 8000, None).unwrap();
    assert!(data.recent.is_empty());
    assert!(data.servers["phone"].is_empty());
}

#[derive(PartialEq, Serialize, Deserialize)]
struct Data {
    format_version: u32,
    hosts: Vec<Entry>,
    active: String,
    #[serde(default)]
    recent: Vec<String>,
    #[serde(default)]
    servers: BTreeMap<String, Vec<StoredServer>>,
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    android_notebooks: notebooks::Books,
    #[serde(flatten)]
    extra: Extra,
}

struct Vault {
    path: PathBuf,
    header: [u8; HEADER],
    key: Key,
}

impl Vault {
    fn read(&self) -> Result<Data, VaultError> {
        let buf = read_file(&self.path)?;
        let mut data = self.decode(&buf)?;
        match data.format_version {
            1 => self.migrate(&mut data, &buf)?,
            2 => (),
            _ => return Err(Locked),
        }
        Ok(data)
    }

    // A backup inspection must never run migrations or change the source.
    fn decode(&self, buf: &[u8]) -> Result<Data, VaultError> {
        if buf.len() < HEADER + 24 + 16 || !buf.starts_with(&self.header) {
            return Err(Locked);
        }
        let nonce = XNonce::from_slice(&buf[HEADER..HEADER + 24]);
        let msg = Payload {
            msg: &buf[HEADER + 24..],
            aad: &self.header,
        };
        let plain = Zeroizing::new(
            XChaCha20Poly1305::new((&*self.key).into())
                .decrypt(nonce, msg)
                .map_err(|_| Locked)?,
        );
        serde_json::from_slice(&plain).map_err(|_| Locked)
    }

    fn migrate(&self, data: &mut Data, encrypted: &[u8]) -> Result<(), VaultError> {
        let dir = self.path.parent().ok_or(Write)?;
        let backup = |n| self.path.with_extension(format!("bak.{n}"));
        for n in 1..=5 {
            match fs::symlink_metadata(backup(n)) {
                Ok(m) if m.is_file() => (),
                Err(e) if e.kind() == std::io::ErrorKind::NotFound => (),
                _ => return Err(Write),
            }
        }
        let mut temp = tempfile::NamedTempFile::new_in(dir).map_err(|_| Write)?;
        temp.write_all(encrypted)
            .and_then(|_| temp.as_file().sync_all())
            .map_err(|_| Write)?;
        for n in (1..5).rev() {
            if backup(n).try_exists().map_err(|_| Write)? {
                fs::rename(backup(n), backup(n + 1)).map_err(|_| Write)?;
            }
        }
        temp.persist(backup(1)).map_err(|_| Write)?;
        fs::File::open(dir)
            .and_then(|d| d.sync_all())
            .map_err(|_| Write)?;
        data.format_version = 2;
        self.write(data)
    }

    // One zeroizing buffer for the SLA1/SLA2 header, nonce, body and tag.
    // Return only ciphertext. A failed serialization or seal clears the body.
    fn seal(&self, data: &Data) -> Result<Vec<u8>, VaultError> {
        let nonce = random::<24>()?;
        let mut sealed = Zeroizing::new(Vec::from(self.header));
        sealed.extend_from_slice(&nonce);
        serde_json::to_writer(&mut *sealed, data).map_err(|_| Write)?;
        if sealed.len() > LIMIT - 16 {
            return Err(Write);
        }
        let tag = XChaCha20Poly1305::new((&*self.key).into())
            .encrypt_in_place_detached((&nonce).into(), &self.header, &mut sealed[HEADER + 24..])
            .map_err(|_| Write)?;
        sealed.extend_from_slice(&tag);
        Ok(std::mem::take(&mut *sealed))
    }

    fn write(&self, data: &Data) -> Result<(), VaultError> {
        atomic_file(&self.path, &self.seal(data)?)
    }
}

pub(crate) fn login(id: &str) -> Result<(Entry, RouteLease), VaultError> {
    let guard = VAULT.lock().map_err(|_| Locked)?;
    let data = guard.as_ref().ok_or(Locked)?.read()?;
    if data.active != id {
        return Err(Invalid);
    }
    let mut entry = data
        .hosts
        .into_iter()
        .find(|h| h.config.id == id)
        .ok_or(Invalid)?;
    entry.config.validate()?;
    if entry.config.unlock && entry.protected.is_none() {
        return Err(Locked);
    }
    entry.reveal()?;
    if ROUTES.borrow().as_deref() != Some(id) {
        ROUTES.send_replace(Some(id.to_owned()));
    }
    Ok((entry, ROUTES.subscribe()))
}

fn update<T>(change: impl FnOnce(&mut Data) -> Result<T, VaultError>) -> Result<T, VaultError> {
    let guard = VAULT.lock().map_err(|_| Locked)?;
    let vault = guard.as_ref().ok_or(Locked)?;
    let mut data = vault.read()?;
    let result = change(&mut data)?;
    vault.write(&data)?;
    Ok(result)
}

// Listeners see every revision, even a switch away and back to the same
// workspace. Updates take place while holding the vault lock.
pub(crate) type RouteLease = tokio::sync::watch::Receiver<Option<String>>;
static ROUTES: std::sync::LazyLock<tokio::sync::watch::Sender<Option<String>>> =
    std::sync::LazyLock::new(|| tokio::sync::watch::channel(None).0);

pub(crate) fn active(lease: &RouteLease, id: &str) -> bool {
    lease.borrow().as_deref() == Some(id) && matches!(lease.has_changed(), Ok(false))
}

#[test]
fn returning_to_a_workspace_never_revives_a_stale_lease() {
    let (route, lease) = tokio::sync::watch::channel(Some("one".into()));
    assert!(active(&lease, "one"));
    assert!(!active(&lease, "two"));
    let epoch = AtomicU64::new(18);
    let reviewed = epoch.load(Ordering::Acquire);
    revoke_routes(&route, &epoch);
    route.send_replace(Some("one".into()));
    assert_ne!(reviewed, epoch.load(Ordering::Acquire));
    // A second write must burn a review even before a session is opened.
    revoke_routes(&route, &epoch);
    revoke_routes(&route, &epoch);
    assert_eq!(epoch.load(Ordering::Acquire), 21);
    route.send_replace(Some("one".into()));
    assert!(!active(&lease, "one"));
    assert!(active(&route.subscribe(), "one"));
}

fn update_routes<T>(
    change: impl FnOnce(&mut Data) -> Result<T, VaultError>,
) -> Result<T, VaultError> {
    update(|data| {
        let result = change(data)?;
        revoke_routes(&ROUTES, &VAULT_EPOCH);
        Ok(result)
    })
}

#[derive(uniffi::Record)]
pub struct Workspaces {
    pub hosts: Vec<HostConfig>,
    pub active: String,
    pub recent: Vec<String>,
    pub servers: Vec<SavedServer>,
    pub pins: std::collections::HashMap<String, String>,
    pub identities: std::collections::HashMap<String, Identity>,
}

#[uniffi::export]
pub fn workspaces() -> Result<Workspaces, VaultError> {
    let data = VAULT
        .lock()
        .map_err(|_| Locked)?
        .as_ref()
        .ok_or(Locked)?
        .read()?;
    Ok(Workspaces {
        identities: data
            .hosts
            .iter()
            .map(|h| Ok((h.config.id.clone(), h.identity()?)))
            .collect::<Result<_, VaultError>>()?,
        pins: data
            .hosts
            .iter()
            .filter_map(|h| Some((h.config.id.clone(), h.fingerprint.clone()?)))
            .collect(),
        servers: data
            .servers
            .get(&data.active)
            .into_iter()
            .flatten()
            .map(|s| s.config.clone())
            .collect(),
        active: data.active,
        recent: data.recent,
        hosts: data.hosts.into_iter().map(|h| h.config).collect(),
    })
}

fn record(recent: &mut Vec<String>, id: String) -> Result<(), VaultError> {
    if id.is_empty()
        || id.len() > 40
        || !id
            .bytes()
            .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_')
    {
        return Err(Invalid);
    }
    recent.retain(|v| v != &id);
    recent.insert(0, id);
    recent.truncate(3);
    Ok(())
}

#[uniffi::export]
pub fn record_action(id: String) -> Result<(), VaultError> {
    update(|data| record(&mut data.recent, id))
}

#[test]
fn recent_actions() {
    let mut list = vec![];
    for id in ["a", "b", "c", "b", "d"] {
        record(&mut list, id.into()).unwrap();
    }
    assert!(record(&mut list, "bad id".into()).is_err());
    assert_eq!(list, ["d", "b", "c"]);
}

#[uniffi::export]
pub fn set_active(id: String) -> Result<(), VaultError> {
    update_routes(|data| {
        if !matches!(id.as_str(), "phone" | "termux")
            && !data.hosts.iter().any(|h| h.config.id == id)
        {
            return Err(Invalid);
        }
        data.active = id;
        Ok(())
    })
}

impl HostConfig {
    pub fn validate(&self) -> Result<(), VaultError> {
        let fields = [&self.name, &self.address, &self.user, &self.directory];
        if fields.iter().any(|s| s.contains(crate::tasks::hidden))
            || fields[..3]
                .iter()
                .any(|s| s.trim().is_empty() || s.len() > 253)
            || self.address.contains(char::is_whitespace)
            || self.user.contains(char::is_whitespace)
            || self.directory.len() > 4096
            || self.port == 0
            || !matches!(self.keepalive, 0 | 15 | 30 | 60 | 120)
        {
            return Err(Invalid);
        }
        Ok(())
    }
}

fn save(data: &mut Data, mut host: HostConfig, reviewed: bool) -> Result<String, VaultError> {
    host.validate()?;
    if host.id.is_empty() {
        host.id = format!("{:032x}", u128::from_be_bytes(random()?));
        data.hosts.push(Entry {
            config: host.clone(),
            fingerprint: None,
            protected: None,
            key: None,
            password: None,
            extra: Extra::new(),
        });
    } else {
        let old = data
            .hosts
            .iter_mut()
            .find(|h| h.config.id == host.id)
            .ok_or(Invalid)?;
        let moved = old.config.address != host.address || old.config.port != host.port;
        if (moved || old.config.user != host.user)
            && (old.identity()?.has_password || old.identity()?.public_key.is_some())
            && !(reviewed && host.strict)
        {
            return Err(Invalid);
        }
        if moved {
            old.fingerprint = None;
        }
        if old.config.unlock && !host.unlock {
            if old.protected.is_none() {
                return Err(Locked);
            }
            old.reveal()?;
        }
        old.config = host.clone();
    }
    data.hosts
        .iter_mut()
        .find(|h| h.config.id == host.id)
        .ok_or(Invalid)?
        .protect()?;
    data.active = host.id.clone();
    Ok(host.id)
}

fn pin(data: &Data, host: &HostConfig) -> Option<String> {
    data.hosts
        .iter()
        .find(|e| {
            e.config.id == host.id && e.config.address == host.address && e.config.port == host.port
        })
        .and_then(|e| e.fingerprint.clone())
}

pub fn saved_key(host: &HostConfig) -> Result<Option<String>, VaultError> {
    let guard = VAULT.lock().map_err(|_| Locked)?;
    Ok(pin(&guard.as_ref().ok_or(Locked)?.read()?, host))
}

fn accept(
    data: &mut Data,
    host: HostConfig,
    old: Option<&str>,
    candidate: &str,
    replace: bool,
) -> Result<(), VaultError> {
    if pin(data, &host).as_deref() != old || (old.is_some_and(|k| k != candidate) && !replace) {
        return Err(Invalid);
    }
    let id = save(data, host, true)?;
    data.hosts
        .iter_mut()
        .find(|h| h.config.id == id)
        .ok_or(Invalid)?
        .fingerprint = Some(candidate.to_owned());
    Ok(())
}

pub fn trust(
    epoch: u64,
    host: HostConfig,
    old: Option<&str>,
    candidate: &str,
    replace: bool,
) -> Result<(), VaultError> {
    update_routes(|data| {
        if epoch != vault_epoch() {
            return Err(Locked);
        }
        accept(data, host, old, candidate, replace)
    })
}

#[uniffi::export]
pub fn save_host(host: HostConfig) -> Result<String, VaultError> {
    update_routes(|data| save(data, host, false))
}

#[uniffi::export]
pub fn delete_host(id: String) -> Result<(), VaultError> {
    update_routes(|data| {
        let i = data
            .hosts
            .iter()
            .position(|h| h.config.id == id)
            .ok_or(Invalid)?;
        data.hosts.remove(i);
        data.servers.remove(&id);
        data.android_notebooks.remove(&id);
        if data.active == id {
            data.active = "phone".into();
        }
        Ok(())
    })
}

use russh::keys::{HashAlg, PrivateKey, ssh_key::private::Ed25519Keypair};

#[derive(PartialEq, Serialize, Deserialize)]
struct Protected {
    iv: Vec<u8>,
    ciphertext: Vec<u8>,
    identity: Identity,
}

#[derive(PartialEq, Clone, Serialize, Deserialize, uniffi::Record)]
pub struct Identity {
    pub public_key: Option<String>,
    pub fingerprint: Option<String>,
    pub has_password: bool,
}

impl Entry {
    fn protect(&mut self) -> Result<(), VaultError> {
        if !self.config.unlock || self.protected.is_some() {
            return Ok(());
        }
        let identity = self.identity()?;
        let bytes =
            Zeroizing::new(serde_json::to_vec(&(&self.key, &self.password)).map_err(|_| Locked)?);
        let (iv, ciphertext) = crate::gate::crypt(&self.config.id, &[], &bytes)?;
        if iv.len() != 12 {
            return Err(Locked);
        }
        self.protected = Some(Protected {
            iv,
            ciphertext: ciphertext.to_vec(),
            identity,
        });
        self.key = None;
        self.password = None;
        Ok(())
    }

    fn reveal(&mut self) -> Result<(), VaultError> {
        if let Some(p) = self.protected.take() {
            if !self.config.unlock || p.iv.len() != 12 {
                return Err(Locked);
            }
            let (_, bytes) = crate::gate::crypt(&self.config.id, &p.iv, &p.ciphertext)?;
            (self.key, self.password) = serde_json::from_slice(&bytes).map_err(|_| Locked)?;
        }
        Ok(())
    }

    fn identity(&self) -> Result<Identity, VaultError> {
        if let Some(p) = &self.protected {
            return Ok(p.identity.clone());
        }
        let key = self
            .key
            .as_ref()
            .map(|k| PrivateKey::from_bytes(k))
            .transpose()
            .map_err(|_| Locked)?;
        let public = key.as_ref().map(PrivateKey::public_key);
        Ok(Identity {
            public_key: public
                .map(|p| p.to_openssh())
                .transpose()
                .map_err(|_| Locked)?,
            fingerprint: public.map(|p| p.fingerprint(HashAlg::Sha256).to_string()),
            has_password: self.password.is_some(),
        })
    }

    fn put_key(&mut self, key: PrivateKey) -> Result<(), VaultError> {
        if self.key.is_some() || key.is_encrypted() || !key.algorithm().is_ed25519() {
            return Err(Invalid);
        }
        self.key = Some(key.to_bytes().map_err(|_| Invalid)?);
        Ok(())
    }
}

fn generate(name: &str) -> Result<PrivateKey, VaultError> {
    let seed = Zeroizing::new(random::<32>()?);
    PrivateKey::new(Ed25519Keypair::from_seed(&seed).into(), name).map_err(|_| Invalid)
}

#[uniffi::export]
pub fn generate_key(id: String) -> Result<(), VaultError> {
    update_routes(|data| {
        let entry = data
            .hosts
            .iter_mut()
            .find(|h| h.config.id == id)
            .ok_or(Invalid)?;
        entry.reveal()?;
        entry.put_key(generate(&entry.config.name)?)?;
        entry.protect()
    })
}

fn read_descriptor(fd: i32) -> Result<Zeroizing<Vec<u8>>, VaultError> {
    use std::{io::Read, os::fd::FromRawFd};
    if fd < 3 {
        return Err(Invalid);
    }
    // Duplicate the picker descriptor while the Android caller still owns it.
    let copy = unsafe { libc::fcntl(fd, libc::F_DUPFD_CLOEXEC, 3) };
    if copy < 0 {
        return Err(Invalid);
    }
    let file = unsafe { fs::File::from_raw_fd(copy) };
    let mut bytes = Zeroizing::new(Vec::with_capacity(65537));
    file.take(65537)
        .read_to_end(&mut bytes)
        .map_err(|_| Invalid)?;
    if bytes.is_empty() || bytes.len() > 65536 {
        return Err(Invalid);
    }
    Ok(bytes)
}

fn single_line(bytes: &[u8]) -> Result<&str, VaultError> {
    let value = std::str::from_utf8(bytes)
        .map_err(|_| Invalid)?
        .trim_end_matches(['\r', '\n']);
    if value.is_empty() || value.len() > 4096 || value.contains(char::is_control) {
        return Err(Invalid);
    }
    Ok(value)
}

fn decode(bytes: &[u8], passphrase: Option<&[u8]>) -> Result<PrivateKey, VaultError> {
    use russh::keys::ssh_key::Kdf;
    let key = PrivateKey::from_openssh(bytes).map_err(|_| Invalid)?;
    match (key.kdf(), passphrase) {
        (Kdf::None, None) if !key.is_encrypted() => Ok(key),
        (
            Kdf::Bcrypt {
                rounds: 1..=256,
                salt,
            },
            Some(pass),
        ) if salt.len() <= 64 => key.decrypt(single_line(pass)?).map_err(|_| Invalid),
        _ => Err(Invalid),
    }
}

#[test]
fn passphrase_import() {
    use russh::keys::ssh_key::{Cipher, Kdf, LineEnding};
    let key = generate("sample").unwrap();
    let enc = key
        .encrypt_with(
            Cipher::Aes256Ctr,
            Kdf::Bcrypt {
                salt: vec![7; 16],
                rounds: 1,
            },
            1234,
            "test",
        )
        .unwrap();
    let text = enc.to_openssh(LineEnding::LF).unwrap();
    assert!(decode(text.as_bytes(), None).is_err());
    assert!(decode(text.as_bytes(), Some(b"wrong")).is_err());
    assert_eq!(
        decode(text.as_bytes(), Some(b"test\n"))
            .unwrap()
            .public_key(),
        key.public_key()
    );
    assert!(single_line(b"a\nb").is_err());
}

#[uniffi::export]
pub fn import_identity(
    id: String,
    fd: i32,
    password: bool,
    passphrase_fd: Option<i32>,
) -> Result<(), VaultError> {
    let epoch = vault_epoch();
    let bytes = read_descriptor(fd)?;
    let key = if password {
        None
    } else {
        let pass = passphrase_fd.map(read_descriptor).transpose()?;
        Some(decode(&bytes, pass.as_ref().map(|v| v.as_slice()))?)
    };
    update_routes(|data| {
        if epoch != vault_epoch() {
            return Err(Locked);
        }
        let entry = data
            .hosts
            .iter_mut()
            .find(|h| h.config.id == id)
            .ok_or(Invalid)?;
        entry.reveal()?;
        if let Some(key) = key {
            entry.put_key(key)?;
        } else {
            if entry.password.is_some() {
                return Err(Invalid);
            }
            entry.password = Some(Zeroizing::new(single_line(&bytes)?.to_owned()));
        }
        entry.protect()
    })
}

fn random<const N: usize>() -> Result<[u8; N], VaultError> {
    let mut out = [0; N];
    getrandom::fill(&mut out).map_err(|_| Write)?;
    Ok(out)
}

use jni::{
    JNIEnv,
    objects::{JByteArray, JObject, JString, JValue},
};

// Kotlin supplies an initialized Android Keystore Cipher. Only ciphertext crosses the UI boundary.
#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_serverlauncher_data_Storage_openNative(
    mut env: JNIEnv,
    _this: JObject,
    path: JString,
    cipher: JObject,
    iv: JByteArray,
    create: bool,
) -> jni::sys::jboolean {
    let open = || -> Option<()> {
        crate::gate::register(&env, &_this)?;
        let path = PathBuf::from(String::from(env.get_string(&path).ok()?));
        let mut guard = VAULT.lock().ok()?;
        if protection::enabled_at(&path).ok()? {
            return None;
        }
        ROUTES.send_replace(None);
        VAULT_EPOCH.fetch_add(1, Ordering::AcqRel);
        if let Some(v) = guard.as_ref() {
            if v.path != path || !v.header.starts_with(MAGIC) {
                return None;
            }
            return v.read().ok().map(|_| ());
        }
        if create != !path.try_exists().ok()? {
            return None;
        }
        let mut header = [0; HEADER];
        header[..4].copy_from_slice(MAGIC);
        header[4..16]
            .copy_from_slice(&<[u8; 12]>::try_from(env.convert_byte_array(iv).ok()?).ok()?);
        let mut key = Zeroizing::new([0; 32]);
        if create {
            getrandom::fill(&mut *key).ok()?;
        } else {
            header = files::read_header(&path, MAGIC).ok()?;
        }
        let input = env
            .byte_array_from_slice(if create { &key[..] } else { &header[16..] })
            .ok()?;
        let output = env.call_method(&cipher, "doFinal", "([B)[B", &[JValue::Object(&input)]);
        if create {
            env.set_byte_array_region(&input, 0, &[0; 32]).ok()?;
        }
        let result = JByteArray::from(output.ok()?.l().ok()?);
        let bytes = Zeroizing::new(env.convert_byte_array(&result).ok()?);
        if create {
            if bytes.len() != 48 {
                return None;
            }
            header[16..].copy_from_slice(&bytes);
        } else {
            if bytes.len() != 32 {
                return None;
            }
            env.set_byte_array_region(&result, 0, &[0; 32]).ok()?;
            key.copy_from_slice(&bytes);
        }
        let vault = Vault { path, header, key };
        if create {
            vault
                .write(&Data {
                    format_version: 2,
                    hosts: vec![],
                    active: "phone".into(),
                    recent: Vec::new(),
                    servers: BTreeMap::new(),
                    android_notebooks: BTreeMap::new(),
                    extra: Extra::new(),
                })
                .ok()?;
        }
        vault.read().ok()?;
        *guard = Some(vault);
        Some(())
    };
    open().is_some().into()
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn closing_retires_authority_without_rewriting_or_deleting_the_vault() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("vault");
        let mut slot = Some(Vault {
            path: path.clone(),
            header: [3; HEADER],
            key: Zeroizing::new([4; 32]),
        });
        let data: Data =
            serde_json::from_str(r#"{"format_version":2,"hosts":[],"active":"phone"}"#).unwrap();
        slot.as_ref().unwrap().write(&data).unwrap();
        let original = fs::read(&path).unwrap();
        let (routes, lease) = tokio::sync::watch::channel(Some("fixture".into()));
        let projects = AtomicU64::new(17);
        let epoch = AtomicU64::new(6);
        retire_vault(&mut slot, &routes, &projects, &epoch);
        assert!(slot.is_none());
        assert!(!active(&lease, "fixture"));
        assert_eq!(projects.load(Ordering::Acquire), 18);
        assert_eq!(epoch.load(Ordering::Acquire), 7);
        retire_vault(&mut slot, &routes, &projects, &epoch);
        assert!(slot.is_none());
        assert_eq!(fs::read(path).unwrap(), original);
    }

    #[test]
    fn migration_has_encrypted_backups() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("vault");
        let vault = Vault {
            path: path.clone(),
            header: [9; HEADER],
            key: Zeroizing::new([3; 32]),
        };
        let mut data: Data =
            serde_json::from_str(r#"{"format_version":1,"hosts":[],"active":"phone","future":42}"#)
                .unwrap();
        let mut history = Vec::new();
        for _ in 0..6 {
            vault.write(&data).unwrap();
            history.push(fs::read(&path).unwrap());
            let upgraded = vault.read().unwrap();
            assert_eq!(upgraded.format_version, 2);
            assert_eq!(upgraded.extra["future"], 42);
            let current = fs::read(&path).unwrap();
            vault.read().unwrap();
            assert_eq!(fs::read(&path).unwrap(), current);
        }
        for i in 1..=5 {
            assert_eq!(
                fs::read(path.with_extension(format!("bak.{i}"))).unwrap(),
                history[6 - i]
            );
        }
        assert!(!path.with_extension("bak.6").exists());
        data.format_version = 3;
        vault.write(&data).unwrap();
        let original = fs::read(&path).unwrap();
        assert!(vault.read().is_err());
        assert_eq!(fs::read(&path).unwrap(), original);
        let path = dir.path().join("blocked");
        fs::create_dir(path.with_extension("bak.1")).unwrap();
        data.format_version = 1;
        let blocked = Vault {
            path: path.clone(),
            ..vault
        };
        blocked.write(&data).unwrap();
        let original = fs::read(&path).unwrap();
        assert!(blocked.read().is_err());
        assert_eq!(fs::read(&path).unwrap(), original);
    }

    #[test]
    fn authenticated_round_trip() {
        use std::os::unix::fs::PermissionsExt;
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("vault");
        let mut vault = Vault {
            path: path.clone(),
            header: [7; HEADER],
            key: Zeroizing::new([1; 32]),
        };
        let mut data: Data =
            serde_json::from_str(r#"{"format_version":1,"hosts":[],"active":"phone","future":42}"#)
                .unwrap();
        let mut host = HostConfig {
            id: String::new(),
            name: "Private host".into(),
            address: "example.test".into(),
            port: 22,
            user: "demo".into(),
            directory: String::new(),
            strict: true,
            unlock: false,
            keepalive: 30,
            password_auth: false,
        };
        let mut disguised = host.clone();
        disguised.address.push('\u{202e}');
        assert!(disguised.validate().is_err());
        host.id = save(&mut data, host.clone(), false).unwrap();
        data.hosts[0].extra.insert("unknown".into(), true.into());
        data.hosts[0]
            .put_key(generate(&host.name).unwrap())
            .unwrap();
        assert!(data.hosts[0].put_key(generate("second").unwrap()).is_err());
        let public = data.hosts[0].identity().unwrap().public_key.unwrap();
        assert!(public.starts_with("ssh-ed25519 ") && public.ends_with(&host.name));
        vault.write(&data).unwrap();
        assert_eq!(
            vault.read().unwrap().hosts[0]
                .identity()
                .unwrap()
                .public_key
                .unwrap(),
            public
        );
        let first = fs::read(&path).unwrap();
        assert!(
            !first
                .windows(host.name.len())
                .any(|w| w == host.name.as_bytes())
        );
        assert_eq!(
            fs::metadata(&path).unwrap().permissions().mode() & 0o777,
            0o600
        );
        let mut read = vault.read().unwrap();
        assert_eq!(read.extra["future"], 42);
        assert_eq!(read.hosts[0].extra["unknown"], true);
        assert_eq!(read.active, host.id);
        accept(&mut read, host.clone(), None, "old", false).unwrap();
        assert!(accept(&mut read, host.clone(), Some("old"), "changed", false).is_err());
        assert_eq!(pin(&read, &host).as_deref(), Some("old"));
        accept(&mut read, host.clone(), Some("old"), "changed", true).unwrap();
        assert!(accept(&mut read, host.clone(), Some("old"), "stale", true).is_err());
        host.port = 2222;
        assert!(save(&mut read, host.clone(), false).is_err());
        host.strict = false;
        assert!(accept(&mut read, host.clone(), None, "new", false).is_err());
        host.strict = true;
        accept(&mut read, host.clone(), None, "new", false).unwrap();
        assert_eq!(pin(&read, &host).as_deref(), Some("new"));
        let mut gated = host.clone();
        gated.unlock = true;
        assert!(matches!(save(&mut read, gated, false), Err(Locked)));
        host.port = 0;
        assert!(save(&mut read, host, false).is_err());
        vault.write(&data).unwrap();
        assert_ne!(first, fs::read(&path).unwrap());
        vault.key[0] ^= 1;
        assert!(vault.read().is_err());
        vault.key[0] ^= 1;
        for i in [0, HEADER, first.len() - 1] {
            let mut bad = first.clone();
            bad[i] ^= 1;
            fs::write(&path, bad).unwrap();
            assert!(vault.read().is_err());
        }
        for n in [0, HEADER - 1, HEADER + 4, first.len() - 1] {
            fs::write(&path, &first[..n]).unwrap();
            assert!(vault.read().is_err());
        }
    }
}
