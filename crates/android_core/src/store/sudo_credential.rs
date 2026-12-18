//! Separate opt-in sudo secret. No secret is exported; no authority to run a
//! privileged command is conferred by merely saving a credential.
use super::*;

#[derive(PartialEq, Deserialize, Serialize)]
#[serde(tag = "protection", rename_all = "snake_case")]
pub(super) enum SavedSudo {
    Vault { value: Zeroizing<String> },
    Device { iv: Vec<u8>, ciphertext: Vec<u8> },
}

fn target<'a>(
    data: &'a mut Data,
    config: &HostConfig,
    pin: &str,
) -> Result<&'a mut Entry, VaultError> {
    if data.active != config.id || !config.strict || pin.is_empty() {
        return Err(Invalid);
    }
    config.validate()?;
    data.hosts
        .iter_mut()
        .find(|entry| entry.config == *config && entry.fingerprint.as_deref() == Some(pin))
        .ok_or(Invalid)
}

fn set(
    data: &mut Data,
    config: &HostConfig,
    pin: &str,
    secret: Option<Zeroizing<String>>,
    expected_remembered: bool,
) -> Result<(), VaultError> {
    let entry = target(data, config, pin)?;
    if entry.sudo_credential.is_some() != expected_remembered {
        return Err(Invalid);
    }
    let stored = match (config.unlock, secret) {
        (_, None) => None,
        (false, Some(value)) => Some(SavedSudo::Vault { value }),
        (true, Some(value)) => {
            let aad = format!("server-launcher-sudo:{}", config.id);
            let (iv, encrypted) = crate::gate::crypt(&aad, &[], value.as_bytes())?;
            if iv.len() != 12 {
                return Err(Locked);
            }
            Some(SavedSudo::Device {
                iv,
                ciphertext: encrypted.to_vec(),
            })
        }
    };
    entry.sudo_credential = stored;
    Ok(())
}

#[uniffi::export]
pub fn sudo_password_remembered(
    config: HostConfig,
    fingerprint: String,
) -> Result<bool, VaultError> {
    let guard = VAULT.lock().map_err(|_| Locked)?;
    let mut data = guard.as_ref().ok_or(Locked)?.read()?;
    Ok(target(&mut data, &config, &fingerprint)?
        .sudo_credential
        .is_some())
}

#[uniffi::export]
pub fn set_sudo_password(
    config: HostConfig,
    fingerprint: String,
    password: Option<Vec<u8>>,
    expected_remembered: bool,
) -> Result<(), VaultError> {
    let epoch = vault_epoch();
    let password = password.map(Zeroizing::new);
    let secret = password
        .as_ref()
        .map(|value| typed_ssh_password(value).map(|text| Zeroizing::new(text.to_owned())))
        .transpose()?;
    update(|data| {
        if epoch != vault_epoch() {
            return Err(Locked);
        }
        set(data, &config, &fingerprint, secret, expected_remembered)
    })
}

#[test]
fn both_ssh_modes_keep_sudo_separate_and_encrypted_in_the_vault() {
    for auth in [false, true] {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("vault");
        let open = || Vault {
            path: path.clone(),
            header: [7; HEADER],
            key: Zeroizing::new([23; 32]),
        };
        let mut data: Data = serde_json::from_str(r#"{"format_version":2,"active":"a","hosts":[{"id":"a","name":"Sample","address":"host.invalid","port":22,"user":"demo","directory":"","strict":true,"unlock":false,"keepalive":30,"password_auth":false,"fingerprint":"fixture-pin"}]}"#).unwrap();
        data.hosts[0].config.password_auth = auth;
        let config = data.hosts[0].config.clone();
        let sudo = "synthetic sudo only";
        let value = || Some(Zeroizing::new(sudo.into()));
        let pin = "fixture-pin";
        assert!(
            !target(&mut data, &config, pin)
                .unwrap()
                .identity()
                .unwrap()
                .has_password
        );
        assert!(set(&mut data, &config, "other-pin", value(), false).is_err());
        let mut other = config.clone();
        other.user.push('x');
        assert!(set(&mut data, &other, pin, value(), false).is_err());
        set(&mut data, &config, pin, value(), false).unwrap();
        assert!(set(&mut data, &config, pin, value(), false).is_err()); // stale initial save can't replace
        set(&mut data, &config, pin, value(), true).unwrap();
        open().write(&data).unwrap();
        let bytes = fs::read(&path).unwrap();
        assert!(!bytes.windows(sudo.len()).any(|b| b == sudo.as_bytes()));
        let mut reopened = open().read().unwrap();
        let entry = target(&mut reopened, &config, pin).unwrap();
        assert!(!entry.identity().unwrap().has_password);
        assert!(
            matches!(&entry.sudo_credential,Some(SavedSudo::Vault { value }) if value.as_str() == sudo)
        );
        set(&mut reopened, &config, pin, None, true).unwrap();
        assert!(
            target(&mut reopened, &config, pin)
                .unwrap()
                .sudo_credential
                .is_none()
        );
        reopened.active = "phone".into();
        assert!(set(&mut reopened, &config, pin, value(), false).is_err());
    }
}
