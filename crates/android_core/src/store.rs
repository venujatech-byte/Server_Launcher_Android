use chacha20poly1305::{
    KeyInit, XChaCha20Poly1305, XNonce,
    aead::{Aead, Payload},
};
use serde::{Deserialize, Serialize};
use std::{collections::BTreeMap, fs, io::Write, path::PathBuf, sync::Mutex};
use zeroize::Zeroizing;

const MAGIC: &[u8] = b"SLA\x01";
const HEADER: usize = 4 + 12 + 48; // version, Keystore IV, wrapped 256-bit key with tag
type Key = Zeroizing<[u8; 32]>;
type Extra = BTreeMap<String, serde_json::Value>;
static VAULT: Mutex<Option<Vault>> = Mutex::new(None);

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

#[derive(Clone, Debug, Serialize, Deserialize, uniffi::Record)]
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

#[derive(Serialize, Deserialize)]
struct Entry {
    #[serde(flatten)]
    config: HostConfig,
    fingerprint: Option<String>,
    #[serde(flatten)]
    extra: Extra,
}

#[derive(Serialize, Deserialize)]
struct Data {
    format_version: u32,
    hosts: Vec<Entry>,
    active: String,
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
        let buf = fs::read(&self.path).map_err(|_| Locked)?;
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
        let data: Data = serde_json::from_slice(&plain).map_err(|_| Locked)?;
        if data.format_version != 1 {
            return Err(Locked);
        }
        Ok(data)
    }

    fn write(&self, data: &Data) -> Result<(), VaultError> {
        let nonce = random::<24>()?;
        let bytes = Zeroizing::new(serde_json::to_vec(data).map_err(|_| Write)?);
        let msg = Payload {
            msg: &bytes,
            aad: &self.header,
        };
        let enc = XChaCha20Poly1305::new((&*self.key).into())
            .encrypt((&nonce).into(), msg)
            .map_err(|_| Write)?;
        let dir = self.path.parent().ok_or(Write)?;
        let mut f = tempfile::NamedTempFile::new_in(dir).map_err(|_| Write)?;
        f.write_all(&self.header)
            .and_then(|_| f.write_all(&nonce))
            .and_then(|_| f.write_all(&enc))
            .and_then(|_| f.as_file().sync_all())
            .map_err(|_| Write)?;
        f.persist(&self.path).map_err(|_| Write)?;
        fs::File::open(dir)
            .and_then(|d| d.sync_all())
            .map_err(|_| Write)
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

#[derive(uniffi::Record)]
pub struct Workspaces {
    pub hosts: Vec<HostConfig>,
    pub active: String,
    pub pins: std::collections::HashMap<String, String>,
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
        pins: data
            .hosts
            .iter()
            .filter_map(|h| Some((h.config.id.clone(), h.fingerprint.clone()?)))
            .collect(),
        active: data.active,
        hosts: data.hosts.into_iter().map(|h| h.config).collect(),
    })
}

#[uniffi::export]
pub fn set_active(id: String) -> Result<(), VaultError> {
    update(|data| {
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
        if fields.iter().any(|s| s.chars().any(char::is_control))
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

fn save(data: &mut Data, mut host: HostConfig) -> Result<String, VaultError> {
    host.validate()?;
    if host.id.is_empty() {
        host.id = format!("{:032x}", u128::from_be_bytes(random()?));
        data.hosts.push(Entry {
            config: host.clone(),
            fingerprint: None,
            extra: Extra::new(),
        });
    } else {
        let old = data
            .hosts
            .iter_mut()
            .find(|h| h.config.id == host.id)
            .ok_or(Invalid)?;
        if old.config.address != host.address || old.config.port != host.port {
            old.fingerprint = None;
        }
        old.config = host.clone();
    }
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
    let id = save(data, host)?;
    data.hosts
        .iter_mut()
        .find(|h| h.config.id == id)
        .ok_or(Invalid)?
        .fingerprint = Some(candidate.to_owned());
    Ok(())
}

pub fn trust(
    host: HostConfig,
    old: Option<&str>,
    candidate: &str,
    replace: bool,
) -> Result<(), VaultError> {
    update(|data| accept(data, host, old, candidate, replace))
}

#[uniffi::export]
pub fn save_host(host: HostConfig) -> Result<String, VaultError> {
    update(|data| save(data, host))
}

#[uniffi::export]
pub fn delete_host(id: String) -> Result<(), VaultError> {
    update(|data| {
        let i = data
            .hosts
            .iter()
            .position(|h| h.config.id == id)
            .ok_or(Invalid)?;
        data.hosts.remove(i);
        if data.active == id {
            data.active = "phone".into();
        }
        Ok(())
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
        let path = PathBuf::from(String::from(env.get_string(&path).ok()?));
        let mut guard = VAULT.lock().ok()?;
        if let Some(v) = guard.as_ref() {
            if v.path != path {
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
            use std::io::Read;
            fs::File::open(&path).ok()?.read_exact(&mut header).ok()?;
            if !header.starts_with(MAGIC) {
                return None;
            }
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
                    format_version: 1,
                    hosts: vec![],
                    active: "phone".into(),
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
        host.id = save(&mut data, host.clone()).unwrap();
        data.hosts[0].extra.insert("unknown".into(), true.into());
        vault.write(&data).unwrap();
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
        save(&mut read, host.clone()).unwrap();
        assert!(read.hosts[0].fingerprint.is_none());
        host.port = 0;
        assert!(save(&mut read, host).is_err());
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
