//! A locally chosen sign-in mode for one verified saved profile. No credentials or recent-session inference.
use super::*;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Deserialize, Serialize, uniffi::Enum)]
#[serde(rename_all = "snake_case")]
pub enum HostAutoMode {
    Disabled,
    SavedSsh,
    Tailscale,
}

#[derive(Clone, Copy)]
pub(crate) enum Automatic {
    Saved(Option<HostAutoMode>),
    Tailscale,
}

/// Called with the vault lock held and before constructing the native route lease.
pub(super) fn authorize(
    data: &Data,
    config: &HostConfig,
    pin: &str,
    mode: Automatic,
) -> Result<(), VaultError> {
    if data.active != config.id || config.unlock || !config.strict || pin.is_empty() {
        return Err(Invalid);
    }
    let entry = data
        .hosts
        .iter()
        .find(|entry| entry.config.id == config.id)
        .ok_or(Invalid)?;
    if entry.config != *config || entry.fingerprint.as_deref() != Some(pin) {
        return Err(Invalid);
    }
    match mode {
        Automatic::Tailscale
            if entry.auto_mode == Some(HostAutoMode::Tailscale) && config.port == 22 =>
        {
            Ok(())
        }
        Automatic::Saved(expected)
            if expected.is_none_or(|value| value == HostAutoMode::SavedSsh)
                && entry.auto_mode == expected =>
        {
            let identity = entry.identity()?;
            if (config.password_auth && identity.has_password)
                || (!config.password_auth && identity.public_key.is_some())
            {
                Ok(())
            } else {
                Err(Invalid)
            }
        }
        _ => Err(Invalid),
    }
}

#[uniffi::export]
pub fn set_host_auto_mode(
    config: HostConfig,
    expected_pin: Option<String>,
    mode: HostAutoMode,
) -> Result<(), VaultError> {
    let epoch = vault_epoch();
    update_routes(|data| {
        if vault_epoch() != epoch {
            return Err(Locked);
        }
        set_mode(data, &config, expected_pin.as_deref(), mode)
    })
}

fn set_mode(
    data: &mut Data,
    config: &HostConfig,
    expected_pin: Option<&str>,
    mode: HostAutoMode,
) -> Result<(), VaultError> {
    if data.active != config.id {
        return Err(Invalid);
    }
    let entry = data
        .hosts
        .iter_mut()
        .find(|host| host.config.id == config.id)
        .ok_or(Invalid)?;
    if entry.config != *config || entry.fingerprint.as_deref() != expected_pin {
        return Err(Invalid);
    }
    if mode != HostAutoMode::Disabled {
        config.validate()?;
        if !config.strict || config.unlock || expected_pin.is_none_or(str::is_empty) {
            return Err(Invalid);
        }
        match mode {
            HostAutoMode::Tailscale if config.port != 22 => return Err(Invalid),
            HostAutoMode::SavedSsh => {
                let identity = entry.identity()?;
                if (config.password_auth && !identity.has_password)
                    || (!config.password_auth && identity.public_key.is_none())
                {
                    return Err(Invalid);
                }
            }
            _ => {}
        }
    }
    entry.auto_mode = Some(mode);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fixture() -> Data {
        serde_json::from_str(r#"{"format_version":2,"active":"fixture","hosts":[{"id":"fixture","name":"Sample","address":"host.invalid","user":"demo","port":22,"directory":"","strict":true,"unlock":false,"keepalive":30,"password_auth":true,"fingerprint":"test-pin"}]}"#).unwrap()
    }

    #[test]
    fn explicit_mode_requires_current_saved_owner_pin_and_policy() {
        let mut data = fixture();
        let cfg = data.hosts[0].config.clone();
        assert!(data.hosts[0].auto_mode.is_none()); // Legacy has no Tailscale intent.
        assert!(set_mode(&mut data, &cfg, Some("test-pin"), HostAutoMode::SavedSsh).is_err());
        set_mode(&mut data, &cfg, Some("test-pin"), HostAutoMode::Tailscale).unwrap();
        assert_eq!(data.hosts[0].auto_mode, Some(HostAutoMode::Tailscale));
        assert!(set_mode(&mut data, &cfg, Some("other"), HostAutoMode::Disabled).is_err());
        let mut other = cfg.clone();
        other.user.push('x');
        assert!(set_mode(&mut data, &other, Some("test-pin"), HostAutoMode::Disabled).is_err());
        data.active = "phone".into();
        assert!(set_mode(&mut data, &cfg, Some("test-pin"), HostAutoMode::Disabled).is_err());
        data.active = cfg.id.clone();
        data.hosts[0].password = Some(Zeroizing::new("synthetic".into()));
        set_mode(&mut data, &cfg, Some("test-pin"), HostAutoMode::SavedSsh).unwrap();
        data.hosts[0].config.port = 2222;
        let alternate = data.hosts[0].config.clone();
        assert!(
            set_mode(
                &mut data,
                &alternate,
                Some("test-pin"),
                HostAutoMode::Tailscale
            )
            .is_err()
        );
        data.hosts[0].config.unlock = true;
        let protected = data.hosts[0].config.clone();
        assert!(
            set_mode(
                &mut data,
                &protected,
                Some("test-pin"),
                HostAutoMode::SavedSsh
            )
            .is_err()
        );
        data.hosts[0].fingerprint = None;
        assert!(set_mode(&mut data, &protected, None, HostAutoMode::Tailscale).is_err());
        set_mode(&mut data, &protected, None, HostAutoMode::Disabled).unwrap();
    }

    #[test]
    fn automatic_admission_uses_the_exact_live_mode_owner_endpoint_pin_and_identity() {
        let mut data = fixture();
        let cfg = data.hosts[0].config.clone();
        let saved = Automatic::Saved(None);
        assert!(authorize(&data, &cfg, "test-pin", saved).is_err());
        data.hosts[0].password = Some(Zeroizing::new("fixture-only".into()));
        authorize(&data, &cfg, "test-pin", saved).unwrap();
        assert!(authorize(&data, &cfg, "test-pin", Automatic::Tailscale).is_err());
        data.hosts[0].auto_mode = Some(HostAutoMode::SavedSsh);
        assert!(authorize(&data, &cfg, "test-pin", saved).is_err());
        authorize(
            &data,
            &cfg,
            "test-pin",
            Automatic::Saved(Some(HostAutoMode::SavedSsh)),
        )
        .unwrap();
        let accepted = Automatic::Saved(Some(HostAutoMode::SavedSsh));
        data.hosts[0].config.address = "retarget.invalid".into(); // ID deliberately unchanged.
        assert!(authorize(&data, &cfg, "test-pin", accepted).is_err());
        data.hosts[0].config = cfg.clone();
        data.hosts[0].fingerprint = Some("other".into());
        assert!(authorize(&data, &cfg, "test-pin", accepted).is_err());
        data.hosts[0].fingerprint = Some("test-pin".into());
        data.hosts[0].auto_mode = Some(HostAutoMode::Disabled);
        assert!(authorize(&data, &cfg, "test-pin", accepted).is_err());
        data.hosts[0].auto_mode = Some(HostAutoMode::Tailscale);
        authorize(&data, &cfg, "test-pin", Automatic::Tailscale).unwrap();
        assert!(authorize(&data, &cfg, "test-pin", accepted).is_err());
        data.active = "phone".into();
        assert!(authorize(&data, &cfg, "test-pin", Automatic::Tailscale).is_err());
    }

    #[test]
    fn changes_retire_consent_but_same_pin_review_does_not() {
        let mut data = fixture();
        let cfg = data.hosts[0].config.clone();
        set_mode(&mut data, &cfg, Some("test-pin"), HostAutoMode::Tailscale).unwrap();
        hosts::accept(&mut data, cfg.clone(), Some("test-pin"), "test-pin", false).unwrap();
        assert_eq!(data.hosts[0].auto_mode, Some(HostAutoMode::Tailscale));
        let mut renamed = cfg.clone();
        renamed.name.push('x');
        hosts::save(&mut data, renamed, false).unwrap();
        assert_eq!(data.hosts[0].auto_mode, Some(HostAutoMode::Tailscale));
        let mut moved = cfg.clone();
        moved.user.push('x');
        hosts::save(&mut data, moved, true).unwrap();
        hosts::save(&mut data, cfg.clone(), true).unwrap();
        assert_eq!(data.hosts[0].auto_mode, Some(HostAutoMode::Disabled));
        set_mode(&mut data, &cfg, Some("test-pin"), HostAutoMode::Tailscale).unwrap();
        hosts::accept(&mut data, cfg, Some("test-pin"), "replacement", true).unwrap();
        assert_eq!(data.hosts[0].auto_mode, Some(HostAutoMode::Disabled));
    }
}
