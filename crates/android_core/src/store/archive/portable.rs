//! Android-only SLAB v1, distinct from desktop SLV1 and Android Keystore blobs.
//! The fixed profile prevents an imported file from selecting an expensive KDF.
use super::*;
use argon2::{Algorithm, Argon2, Params, Version};
use std::collections::BTreeSet;

const FORMAT: &[u8; 5] = b"SLAB\x01";
const PREFIX: usize = FORMAT.len() + 16 + 24;
static DERIVING: Mutex<()> = Mutex::new(());

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Document {
    pub created: u64,
    pub data: Data,
}

fn key(password: &[u8], salt: &[u8]) -> Result<Key, VaultError> {
    if password.len() > 512
        || !std::str::from_utf8(password)
            .is_ok_and(|v| v.trim().chars().count() >= 12 && !v.contains(char::is_control))
    {
        return Err(Invalid);
    }
    let _limit = DERIVING.lock().map_err(|_| Locked)?;
    let params = Params::new(65_536, 3, 4, Some(32)).map_err(|_| Locked)?;
    let mut key = Zeroizing::new([0; 32]);
    Argon2::new(Algorithm::Argon2id, Version::V0x13, params)
        .hash_password_into(password, salt, key.as_mut())
        .map_err(|_| Locked)?;
    Ok(key)
}

fn id(value: &str) -> bool {
    value.len() == 32 && value.bytes().all(|c| c.is_ascii_hexdigit())
}

fn portable_page(name: &str) -> bool {
    matches!(name, "commands" | "scripts" | "shortcuts" | "projects")
}

pub(super) fn validate(data: &Data) -> Result<(), VaultError> {
    if data.format_version != 2
        || data.active != "phone"
        || !data.recent.is_empty()
        || !data.extra.is_empty()
        || data.hosts.len() > 256
    {
        return Err(Invalid);
    }
    let mut workspaces = BTreeSet::from(["phone", "termux"]);
    for e in &data.hosts {
        e.config.validate()?;
        if !e.config.strict
            || !e.extra.is_empty()
            || e.fingerprint.is_some()
            || e.protected.is_some()
            || !id(&e.config.id)
            || !workspaces.insert(&e.config.id)
        {
            return Err(Invalid);
        }
        if let Some(bytes) = &e.key {
            if bytes.len() > 65_536 {
                return Err(Invalid);
            }
            let identity = PrivateKey::from_bytes(bytes).map_err(|_| Invalid)?;
            if identity.is_encrypted() || !identity.algorithm().is_ed25519() {
                return Err(Invalid);
            }
        }
        if let Some(secret) = &e.password
            && single_line(secret.as_bytes())? != secret.as_str()
        {
            return Err(Invalid);
        }
    }
    for (workspace, projects) in &data.servers {
        let mut ports = BTreeSet::new();
        let mut keys = BTreeSet::new();
        if !workspaces.contains(workspace.as_str())
            || projects.len() > 64
            || projects.iter().any(|item| {
                !item.config.valid()
                    || !item.extra.is_empty()
                    || !ports.insert(item.config.port)
                    || (!item.key.is_empty() && (!id(&item.key) || !keys.insert(&item.key)))
            })
        {
            return Err(Invalid);
        }
    }
    let mut total = 0;
    for (workspace, pages) in &data.android_notebooks {
        if !workspaces.contains(workspace.as_str()) {
            return Err(Invalid);
        }
        for (name, page) in pages {
            total += page.len();
            if !portable_page(name)
                || page.len() > 256 * 1024
                || total > 4 * 1024 * 1024
                || !matches!(
                    serde_json::from_str::<serde_json::Value>(page),
                    Ok(serde_json::Value::Array(_) | serde_json::Value::Object(_))
                )
            {
                return Err(Invalid);
            }
        }
    }
    Ok(())
}

pub(super) fn capture(mut data: Data, include: bool) -> Result<Document, VaultError> {
    // Never transfer session state, machine-bound key wrappers or any trust grants.
    data.active = "phone".into();
    data.recent.clear();
    data.extra.clear();
    for e in &mut data.hosts {
        if include {
            if e.config.unlock != e.protected.is_some() {
                return Err(Locked);
            }
            e.reveal()?;
        } else {
            e.key = None;
            e.password = None;
            e.protected = None;
        }
        e.config.strict = true;
        e.fingerprint = None;
        e.extra.clear();
    }
    for item in data.servers.values_mut().flatten() {
        item.extra.clear();
    }
    data.android_notebooks.retain(|_, pages| {
        pages.retain(|key, _| portable_page(key));
        !pages.is_empty()
    });
    validate(&data)?;
    Ok(Document {
        created: now()?,
        data,
    })
}

pub(super) fn seal(doc: &Document, password: &[u8]) -> Result<Vec<u8>, VaultError> {
    let mut out = Vec::from(FORMAT.as_slice());
    let salt = random::<16>()?;
    let nonce = random::<24>()?;
    out.extend_from_slice(&salt);
    out.extend_from_slice(&nonce);
    let key = key(password, &salt)?;
    let body = Zeroizing::new(serde_json::to_vec(doc).map_err(|_| Write)?);
    if body.len() + PREFIX + 16 > LIMIT {
        return Err(Invalid);
    }
    let cipher = XChaCha20Poly1305::new((&*key).into());
    let ciphertext = cipher
        .encrypt(
            (&nonce).into(),
            Payload {
                msg: &body,
                aad: &out,
            },
        )
        .map_err(|_| Write)?;
    let verified = Zeroizing::new(
        cipher
            .decrypt(
                (&nonce).into(),
                Payload {
                    msg: &ciphertext,
                    aad: &out,
                },
            )
            .map_err(|_| Write)?,
    );
    if verified != body {
        return Err(Write);
    }
    out.extend_from_slice(&ciphertext);
    Ok(out)
}

pub(super) fn open(bytes: &[u8], password: &[u8]) -> Result<Document, VaultError> {
    if !(PREFIX + 16..=LIMIT).contains(&bytes.len()) || !bytes.starts_with(FORMAT) {
        return Err(Invalid);
    }
    let key = key(password, &bytes[FORMAT.len()..PREFIX - 24])?;
    let nonce = XNonce::from_slice(&bytes[PREFIX - 24..PREFIX]);
    let body = Zeroizing::new(
        XChaCha20Poly1305::new((&*key).into())
            .decrypt(
                nonce,
                Payload {
                    msg: &bytes[PREFIX..],
                    aad: &bytes[..PREFIX],
                },
            )
            .map_err(|_| Invalid)?,
    );
    let doc: Document = serde_json::from_slice(&body).map_err(|_| Invalid)?;
    // Our only accepted wire representation is the canonical writer's output.
    // This also rejects duplicated keys or dropped fields at any typed level.
    if doc.created > 253_402_300_799
        || Zeroizing::new(serde_json::to_vec(&doc).map_err(|_| Invalid)?) != body
    {
        return Err(Invalid);
    }
    validate(&doc.data)?;
    Ok(doc)
}

pub(super) fn rewrap(data: &mut Data, import_credentials: bool) -> Result<u32, VaultError> {
    let mut omitted = 0;
    for e in &mut data.hosts {
        if !import_credentials {
            omitted += u32::from(e.key.is_some() || e.password.is_some());
            e.key = None;
            e.password = None;
        }
        if e.config.unlock {
            // Never silently turn hardware-authenticated identities into plain vault entries.
            let expected =
                Zeroizing::new(serde_json::to_vec(&(&e.key, &e.password)).map_err(|_| Locked)?);
            e.protect()?;
            let encoded = Zeroizing::new(serde_json::to_vec(e).map_err(|_| Locked)?);
            let mut check: Entry = serde_json::from_slice(&encoded).map_err(|_| Locked)?;
            check.reveal()?;
            let actual = Zeroizing::new(
                serde_json::to_vec(&(&check.key, &check.password)).map_err(|_| Locked)?,
            );
            if actual != expected || e.protected.is_none() {
                return Err(Locked);
            }
        }
        e.identity()?;
    }
    Ok(omitted)
}
