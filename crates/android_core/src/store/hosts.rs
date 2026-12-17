//! Saved SSH profiles, pin reviews and session admission.
use super::*;

pub(crate) fn login(
    id: &str,
    reviewed: Option<(&HostConfig, &str)>,
    automatic: Option<Automatic>,
) -> Result<(Entry, RouteLease), VaultError> {
    let guard = VAULT.lock().map_err(|_| Locked)?;
    let data = guard.as_ref().ok_or(Locked)?.read()?;
    if let Some(mode) = automatic {
        let (config, pin) = reviewed.ok_or(Invalid)?;
        host_auto::authorize(&data, config, pin, mode)?;
    }
    // Authorization has already checked the exact route for automatic saved login.
    // Keep its saved credential; explicit password and Tailscale never reveal it.
    let reviewed = if matches!(automatic, Some(Automatic::Saved(_))) {
        None
    } else {
        reviewed
    };
    let entry = login_entry(data, id, reviewed)?;
    if ROUTES.borrow().as_deref() != Some(id) {
        ROUTES.send_replace(Some(id.to_owned()));
    }
    Ok((entry, ROUTES.subscribe()))
}

fn login_entry(
    data: Data,
    id: &str,
    reviewed: Option<(&HostConfig, &str)>,
) -> Result<Entry, VaultError> {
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
    if let Some((config, pin)) = reviewed {
        if !config.strict
            || pin.is_empty()
            || entry.config != *config
            || entry.fingerprint.as_deref() != Some(pin)
        {
            return Err(Invalid);
        }
        // A one-off method still needs the real Keystore gate, but does
        // not deserialize protected credentials or retrieve a fallback.
        drop(entry.open_identity()?);
        entry.password = None;
        entry.key = None;
    } else {
        entry.reveal()?;
    }
    Ok(entry)
}

pub(super) fn password_target(
    data: &Data,
    config: &HostConfig,
    expected_pin: Option<&str>,
    setting: bool,
) -> Result<usize, VaultError> {
    if data.active != config.id
        || (setting
            && (!config.strict || !config.password_auth || expected_pin.is_none_or(str::is_empty)))
    {
        return Err(Invalid);
    }
    let index = data
        .hosts
        .iter()
        .position(|entry| entry.config == *config && entry.fingerprint.as_deref() == expected_pin)
        .ok_or(Invalid)?;
    let entry = &data.hosts[index];
    if entry.has_password() == setting {
        return Err(Invalid);
    }
    if entry.config.unlock != entry.protected.is_some() {
        return Err(Locked);
    }
    Ok(index)
}

pub(super) fn set_password(
    data: &mut Data,
    config: &HostConfig,
    expected_pin: Option<&str>,
    password: Option<Zeroizing<String>>,
) -> Result<(), VaultError> {
    let index = password_target(data, config, expected_pin, password.is_some())?;
    let entry = &mut data.hosts[index];
    entry.reveal()?;
    entry.password = password;
    entry.protect()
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

pub(super) fn save(
    data: &mut Data,
    mut host: HostConfig,
    reviewed: bool,
) -> Result<String, VaultError> {
    host.validate()?;
    if host.id.is_empty() {
        host.id = format!("{:032x}", u128::from_be_bytes(random()?));
        data.hosts.push(Entry {
            config: host.clone(),
            fingerprint: None,
            auto_mode: Some(HostAutoMode::Disabled),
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
            && (old.has_password()
                || (old.identity()?.public_key.is_some() && !(reviewed && host.strict)))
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
        if moved
            || old.config.user != host.user
            || old.config.password_auth != host.password_auth
            || old.config.unlock != host.unlock
            || old.config.strict != host.strict
        {
            old.auto_mode = Some(HostAutoMode::Disabled);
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

pub(super) fn pin(data: &Data, host: &HostConfig) -> Option<String> {
    data.hosts
        .iter()
        .find(|e| {
            e.config.id == host.id && e.config.address == host.address && e.config.port == host.port
        })
        .and_then(|e| e.fingerprint.clone())
}

pub(crate) fn saved_key(host: &HostConfig) -> Result<Option<String>, VaultError> {
    let guard = VAULT.lock().map_err(|_| Locked)?;
    Ok(pin(&guard.as_ref().ok_or(Locked)?.read()?, host))
}

pub(super) fn accept(
    data: &mut Data,
    host: HostConfig,
    old: Option<&str>,
    candidate: &str,
    replace: bool,
) -> Result<(), VaultError> {
    if pin(data, &host).as_deref() != old || (old.is_some_and(|k| k != candidate) && !replace) {
        return Err(Invalid);
    }
    // Imported passwords without a pin also need a fresh explicit enrollment.
    if old != Some(candidate)
        && data
            .hosts
            .iter()
            .any(|e| e.config.id == host.id && e.has_password())
    {
        return Err(Invalid);
    }
    let id = save(data, host, true)?;
    let entry = data
        .hosts
        .iter_mut()
        .find(|h| h.config.id == id)
        .ok_or(Invalid)?;
    if entry.fingerprint.as_deref() != Some(candidate) {
        entry.auto_mode = Some(HostAutoMode::Disabled);
    }
    entry.fingerprint = Some(candidate.to_owned());
    Ok(())
}

pub(crate) fn trust(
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

#[test]
fn reviewed_route_cannot_use_or_mutate_saved_credentials() {
    fn fixture() -> Data {
        serde_json::from_str(r#"{"format_version":2,"active":"a","hosts":[{"id":"a","name":"Demo","address":"host.example","port":22,"user":"demo","directory":"","strict":true,"unlock":false,"keepalive":30,"password_auth":true,"fingerprint":"approved","password":"fixture"}]}"#).unwrap()
    }
    let config = fixture().hosts.remove(0).config;
    let check = |d: Data| login_entry(d, "a", Some((&config, "approved")));
    let manual = check(fixture()).unwrap();
    assert!(manual.password.is_none() && manual.key.is_none());
    assert!(
        login_entry(fixture(), "a", None)
            .unwrap()
            .password
            .is_some()
    );
    let mut other = fixture();
    other.active = "b".into();
    assert!(check(other).is_err());
    let mut replaced = fixture();
    replaced.hosts[0].fingerprint = Some("replacement".into());
    assert!(check(replaced).is_err());
    let edits: [fn(&mut HostConfig); 8] = [
        |h: &mut HostConfig| h.user.push('x'),
        |h| h.address.push('z'),
        |h| h.port = 0,
        |h| h.strict = false,
        |h| h.password_auth = false,
        |h| h.directory.push('x'),
        |h| h.keepalive = 0,
        |h| h.unlock = true,
    ];
    for update in edits {
        let mut stale = fixture();
        update(&mut stale.hosts[0].config);
        assert!(check(stale).is_err());
    }
}

#[test]
fn password_storage_requires_the_active_review_and_no_overwrite() {
    let mut data: Data = serde_json::from_str(r#"{"format_version":2,"active":"a","hosts":[{"id":"a","name":"Demo","address":"host.example","port":22,"user":"demo","directory":"","strict":true,"unlock":false,"keepalive":30,"password_auth":true,"fingerprint":"approved"}]}"#).unwrap();
    let config = data.hosts[0].config.clone();
    let value = || Some(Zeroizing::new("  café  ".to_owned()));
    assert!(set_password(&mut data, &config, None, value()).is_err());
    assert!(set_password(&mut data, &config, Some("changed"), value()).is_err());
    let mut stale = config.clone();
    stale.user.push('x');
    assert!(set_password(&mut data, &stale, Some("approved"), value()).is_err());
    data.active = "phone".into();
    assert!(set_password(&mut data, &config, Some("approved"), value()).is_err());
    data.active = config.id.clone();
    let mut key_mode = config.clone();
    key_mode.password_auth = false;
    data.hosts[0].config = key_mode.clone();
    assert!(set_password(&mut data, &key_mode, Some("approved"), value()).is_err());
    data.hosts[0].config = config.clone();
    assert!(!data.hosts[0].has_password());
    set_password(&mut data, &config, Some("approved"), value()).unwrap();
    assert!(
        set_password(
            &mut data,
            &config,
            Some("approved"),
            Some(Zeroizing::new("different".into()))
        )
        .is_err()
    );
    assert_eq!(
        data.hosts[0].password.as_ref().unwrap().as_str(),
        "  café  "
    );

    // Forget remains available for a dormant password with no current pin.
    data.hosts[0].config = key_mode.clone();
    data.hosts[0].fingerprint = None;
    assert!(set_password(&mut data, &key_mode, Some("approved"), None).is_err());
    set_password(&mut data, &key_mode, None, None).unwrap();
    assert!(!data.hosts[0].has_password());
    assert_eq!(data.hosts[0].config, key_mode);
}

#[test]
fn reviewed_profile_edits_do_not_rebind_a_legacy_or_verified_password() {
    let mut data: Data = serde_json::from_str(r#"{"format_version":2,"active":"a","hosts":[{"id":"a","name":"Demo","address":"host.example","port":22,"user":"demo","directory":"","strict":true,"unlock":false,"keepalive":30,"password_auth":true,"fingerprint":"approved","password":"fixture"}]}"#).unwrap();
    let config = data.hosts[0].config.clone();
    let route_edits: [fn(&mut HostConfig); 3] = [
        |h| h.address.push('x'),
        |h| h.port = 2222,
        |h| h.user.push('x'),
    ];
    for edit in route_edits {
        let mut changed = config.clone();
        edit(&mut changed);
        assert!(save(&mut data, changed, true).is_err());
    }
    assert!(accept(&mut data, config.clone(), Some("approved"), "new", true).is_err());
    accept(
        &mut data,
        config.clone(),
        Some("approved"),
        "approved",
        false,
    )
    .unwrap();
    data.hosts[0].fingerprint = None;
    assert!(accept(&mut data, config.clone(), None, "new", false).is_err());
    set_password(&mut data, &config, None, None).unwrap();
    let mut key_only = config;
    key_only.password_auth = false;
    data.hosts[0].config = key_only.clone();
    data.hosts[0]
        .put_key(generate("isolated fixture").unwrap())
        .unwrap();
    accept(&mut data, key_only.clone(), None, "first", false).unwrap();
    accept(
        &mut data,
        key_only.clone(),
        Some("first"),
        "replacement",
        true,
    )
    .unwrap();
    key_only.user.push('x');
    accept(
        &mut data,
        key_only,
        Some("replacement"),
        "replacement",
        false,
    )
    .unwrap();
    assert!(data.hosts[0].identity().unwrap().public_key.is_some());
}
