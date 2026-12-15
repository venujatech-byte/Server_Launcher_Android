//! JNI entry point for opening the legacy Android Keystore vault.
use super::*;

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
