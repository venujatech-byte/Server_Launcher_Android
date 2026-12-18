use chacha20poly1305::{
    KeyInit, XChaCha20Poly1305, XNonce,
    aead::{Aead, AeadInPlace, Payload},
};
use jni::{
    JNIEnv,
    objects::{JByteArray, JObject, JString, JValue},
};
use russh::keys::PrivateKey;
use serde::{Deserialize, Serialize};
use std::sync::atomic::{AtomicU64, Ordering};
use std::{collections::BTreeMap, fs, io::Write, path::PathBuf, sync::Mutex};
use zeroize::Zeroizing;

mod archive;
mod files;
use files::{LIMIT, atomic_file, read_file};
pub(crate) mod docker_access;
mod host_auto;
mod hosts;
mod identity;
mod kdf;
mod notebooks;
mod open;
mod projects;
mod protection;
pub(crate) mod sudo_credential;

#[cfg(test)]
mod tests;

pub(crate) use host_auto::Automatic;
pub use host_auto::HostAutoMode;
use hosts::save;
pub(crate) use hosts::{RouteAuth, login, saved_key, trust};
use identity::{decode, generate, read_descriptor, read_password_descriptor};
pub(crate) use projects::saved_project;
use projects::set_server;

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
    #[serde(default, skip_serializing_if = "Option::is_none")]
    auto_mode: Option<HostAutoMode>,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    docker_read_sudo: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    sudo_credential: Option<sudo_credential::SavedSudo>,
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

static PROJECTS: AtomicU64 = AtomicU64::new(0);

pub(crate) fn project_epoch() -> u64 {
    PROJECTS.load(Ordering::Acquire)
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
    #[uniffi(default = None)]
    pub auto_modes: Option<std::collections::HashMap<String, HostAutoMode>>,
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
        auto_modes: Some(
            data.hosts
                .iter()
                .filter_map(|h| Some((h.config.id.clone(), h.auto_mode?)))
                .collect(),
        ),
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

// Shared by portable credential validation and descriptor imports.
fn single_line(bytes: &[u8]) -> Result<&str, VaultError> {
    let value = std::str::from_utf8(bytes)
        .map_err(|_| Invalid)?
        .trim_end_matches(['\r', '\n']);
    if value.is_empty() || value.len() > 4096 || value.contains(char::is_control) {
        return Err(Invalid);
    }
    Ok(value)
}

pub(crate) const SSH_PASSWORD_LIMIT: usize = 4096;

pub(crate) fn typed_ssh_password(bytes: &[u8]) -> Result<&str, VaultError> {
    if !(1..=SSH_PASSWORD_LIMIT).contains(&bytes.len()) {
        return Err(Invalid);
    }
    let text = std::str::from_utf8(bytes).map_err(|_| Invalid)?;
    (!text.contains(char::is_control))
        .then_some(text)
        .ok_or(Invalid)
}

#[uniffi::export]
pub fn set_ssh_password(
    config: HostConfig,
    expected_pin: Option<String>,
    password: Option<Vec<u8>>,
) -> Result<(), VaultError> {
    let epoch = vault_epoch();
    let bytes = password.map(Zeroizing::new);
    let value = bytes
        .as_ref()
        .map(|bytes| typed_ssh_password(bytes).map(|text| Zeroizing::new(text.to_owned())))
        .transpose()?;
    write_password(epoch, &config, expected_pin.as_deref(), value)
}

#[uniffi::export]
pub fn import_ssh_password(
    config: HostConfig,
    expected_pin: String,
    fd: i32,
) -> Result<(), VaultError> {
    let epoch = vault_epoch();
    {
        // Do not read a password document if the scope or device gate is stale.
        let guard = VAULT.lock().map_err(|_| Locked)?;
        let data = guard.as_ref().ok_or(Locked)?.read()?;
        if epoch != vault_epoch() {
            return Err(Locked);
        }
        let index = hosts::password_target(&data, &config, Some(&expected_pin), true)?;
        drop(data.hosts[index].open_identity()?);
    }
    let value = read_password_descriptor(fd)?;
    write_password(epoch, &config, Some(&expected_pin), Some(value))
}

fn write_password(
    epoch: u64,
    config: &HostConfig,
    expected_pin: Option<&str>,
    password: Option<Zeroizing<String>>,
) -> Result<(), VaultError> {
    update_routes(|data| {
        if epoch != vault_epoch() {
            return Err(Locked);
        }
        hosts::set_password(data, config, expected_pin, password)
    })
}

#[uniffi::export]
pub fn import_identity(
    id: String,
    fd: i32,
    password: bool,
    passphrase_fd: Option<i32>,
) -> Result<(), VaultError> {
    if password {
        // Password documents require the exact reviewed host/account/pin import.
        return Err(Invalid);
    }
    let epoch = vault_epoch();
    let bytes = read_descriptor(fd)?;
    let pass = passphrase_fd.map(read_descriptor).transpose()?;
    let key = decode(&bytes, pass.as_ref().map(|v| v.as_slice()))?;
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
        entry.put_key(key)?;
        entry.protect()
    })
}

fn random<const N: usize>() -> Result<[u8; N], VaultError> {
    let mut out = [0; N];
    getrandom::fill(&mut out).map_err(|_| Write)?;
    Ok(out)
}
