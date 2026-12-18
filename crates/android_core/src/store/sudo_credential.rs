//! Separate opt-in sudo secret. No secret is exported; no authority to run a
//! privileged command is conferred by merely saving a credential.
use super::*;
use crate::ssh::Session;
use std::sync::LazyLock;
#[cfg(test)]
use std::sync::{Arc, atomic::AtomicUsize};
use tokio::sync::watch;

static SUDO_CHANGES: LazyLock<watch::Sender<()>> = LazyLock::new(|| watch::channel(()).0);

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

fn set_slot(
    data: &mut Data,
    config: &HostConfig,
    pin: &str,
    secret: Option<Zeroizing<String>>,
    expected_remembered: bool,
    changes: &watch::Sender<()>,
) -> Result<(), VaultError> {
    set(data, config, pin, secret, expected_remembered)?;
    // In production this is inside the vault write lock, before committing.
    // A failed disk write can retire a review, but cannot revive an older one.
    changes.send_replace(());
    Ok(())
}

/// Native metadata only. Never put decrypted credential bytes in a review.
pub(crate) struct Review {
    config: HostConfig,
    pin: String,
    route: String,
    vault: u64,
    changes: watch::Receiver<()>,
    #[cfg(test)]
    fixture: Option<Arc<Fixture>>,
}

impl Review {
    pub(crate) fn prepare(
        session: &Session,
        config: HostConfig,
        pin: String,
    ) -> Result<Option<Self>, VaultError> {
        let guard = VAULT.lock().map_err(|_| Locked)?;
        let mut data = guard.as_ref().ok_or(Locked)?.read()?;
        Self::capture(&mut data, session, config, pin, SUDO_CHANGES.subscribe())
    }

    fn capture(
        data: &mut Data,
        session: &Session,
        config: HostConfig,
        pin: String,
        changes: watch::Receiver<()>,
    ) -> Result<Option<Self>, VaultError> {
        let route = format!(
            "{}@[{}]:{}\n{pin}",
            config.user, config.address, config.port
        );
        if !session.connected() || session.workspace != config.id || session.route != route {
            return Err(Invalid);
        }
        let entry = target(data, &config, &pin)?;
        match (&entry.sudo_credential, config.unlock) {
            (None, _) => return Ok(None),
            (Some(SavedSudo::Vault { .. }), false) => {}
            (Some(SavedSudo::Device { iv, .. }), true) if iv.len() == 12 => {}
            _ => return Err(Invalid),
        }
        Ok(Some(Self {
            config,
            pin,
            route,
            vault: vault_epoch(),
            changes,
            #[cfg(test)]
            fixture: None,
        }))
    }

    fn same_vault(&self) -> bool {
        #[cfg(test)]
        if self.fixture.is_some() {
            return true;
        }
        self.vault == vault_epoch()
    }

    pub(crate) fn current(&self, session: &Session) -> bool {
        self.same_vault()
            && matches!(self.changes.has_changed(), Ok(false))
            && session.connected()
            && session.workspace == self.config.id
            && session.route == self.route
    }

    pub(crate) fn watch(&self) -> watch::Receiver<()> {
        self.changes.clone()
    }

    /// Only called after the exact reviewed operation's stderr challenge.
    pub(crate) fn secret(&self, session: &Session) -> Result<Zeroizing<Vec<u8>>, VaultError> {
        #[cfg(test)]
        if let Some(fixture) = &self.fixture {
            fixture.lookups.fetch_add(1, Ordering::AcqRel);
            let mut data = fixture.data.lock().map_err(|_| Locked)?;
            return self.read(&mut data, session);
        }
        let guard = VAULT.lock().map_err(|_| Locked)?;
        let mut data = guard.as_ref().ok_or(Locked)?.read()?;
        self.read(&mut data, session)
    }

    fn read(&self, data: &mut Data, session: &Session) -> Result<Zeroizing<Vec<u8>>, VaultError> {
        if !self.current(session) {
            return Err(Invalid);
        }
        let entry = target(data, &self.config, &self.pin)?;
        let result = match (&entry.sudo_credential, self.config.unlock) {
            (Some(SavedSudo::Vault { value }), false) => Zeroizing::new(value.as_bytes().to_vec()),
            (Some(SavedSudo::Device { iv, ciphertext }), true) if iv.len() == 12 => {
                let aad = format!("server-launcher-sudo:{}", self.config.id);
                crate::gate::crypt(&aad, iv, ciphertext)?.1
            }
            _ => return Err(Invalid),
        };
        typed_ssh_password(&result)?;
        if !self.current(session) {
            return Err(Invalid);
        }
        Ok(result)
    }
}

#[cfg(test)]
pub(crate) struct Fixture {
    data: Mutex<Data>,
    changes: watch::Sender<()>,
    pub(crate) lookups: AtomicUsize,
    config: HostConfig,
    pin: String,
}

#[cfg(test)]
impl Fixture {
    pub(crate) fn new(config: HostConfig, pin: String) -> Arc<Self> {
        let data = Data {
            format_version: 2,
            hosts: vec![Entry {
                config: config.clone(),
                fingerprint: Some(pin.clone()),
                auto_mode: None,
                docker_read_sudo: false,
                sudo_credential: None,
                protected: None,
                key: None,
                password: None,
                extra: Default::default(),
            }],
            active: config.id.clone(),
            recent: Vec::new(),
            servers: Default::default(),
            android_notebooks: Default::default(),
            extra: Default::default(),
        };
        Arc::new(Self {
            data: Mutex::new(data),
            changes: watch::channel(()).0,
            lookups: AtomicUsize::new(0),
            config,
            pin,
        })
    }

    pub(crate) fn set(&self, secret: Option<&str>, present: bool) {
        set_slot(
            &mut self.data.lock().unwrap(),
            &self.config,
            &self.pin,
            secret.map(|value| Zeroizing::new(value.into())),
            present,
            &self.changes,
        )
        .unwrap();
    }

    pub(crate) fn prepare(self: &Arc<Self>, session: &Session) -> Option<Review> {
        let mut data = self.data.lock().unwrap();
        Review::capture(
            &mut data,
            session,
            self.config.clone(),
            self.pin.clone(),
            self.changes.subscribe(),
        )
        .unwrap()
        .map(|mut review| {
            review.fixture = Some(self.clone());
            review
        })
    }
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
        set_slot(
            data,
            &config,
            &fingerprint,
            secret,
            expected_remembered,
            &SUDO_CHANGES,
        )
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
