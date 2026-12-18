//! A read-only Docker transport preference for the current verified SSH route.
//! Never stores sudo credentials or changes access to the daemon.
use super::*;
use crate::ssh::Session;

fn reviewed<'a>(data: &'a mut Data, id: &str, route: &str) -> Result<&'a mut Entry, VaultError> {
    if data.active != id {
        return Err(Invalid);
    }
    let entry = data
        .hosts
        .iter_mut()
        .find(|h| h.config.id == id)
        .ok_or(Invalid)?;
    let h = &entry.config;
    let pin = entry.fingerprint.as_deref().ok_or(Invalid)?;
    if !h.strict
        || pin.is_empty()
        || route != format!("{}@[{}]:{}\n{}", h.user, h.address, h.port, pin)
    {
        return Err(Invalid);
    }
    Ok(entry)
}

pub(crate) fn remembered(session: &Session) -> Result<bool, VaultError> {
    let guard = VAULT.lock().map_err(|_| Locked)?;
    let mut data = guard.as_ref().ok_or(Locked)?.read()?;
    if !session.connected() {
        return Err(Invalid);
    }
    Ok(reviewed(&mut data, &session.workspace, &session.route)?.docker_read_sudo)
}

pub(crate) fn set(session: &Session, sudo: bool) -> Result<(), VaultError> {
    update(|data| {
        if !session.connected() {
            return Err(Invalid);
        }
        reviewed(data, &session.workspace, &session.route)?.docker_read_sudo = sudo;
        Ok(())
    })
}

#[test]
fn requires_exact_vault_route_and_forgets_on_identity_change() {
    let mut data: Data = serde_json::from_str(r#"{"format_version":2,"active":"a","hosts":[{"id":"a","name":"Demo","address":"host.invalid","port":22,"user":"demo","directory":"","strict":true,"unlock":false,"keepalive":30,"password_auth":true,"fingerprint":"pin"}]}"#).unwrap();
    let route = "demo@[host.invalid]:22\npin";
    assert!(!reviewed(&mut data, "a", route).unwrap().docker_read_sudo);
    reviewed(&mut data, "a", route).unwrap().docker_read_sudo = true;
    for wrong in [
        "other@[host.invalid]:22\npin",
        "demo@[other.invalid]:22\npin",
        "demo@[host.invalid]:2222\npin",
        "demo@[host.invalid]:22\nreplacement",
    ] {
        assert!(reviewed(&mut data, "a", wrong).is_err());
    }
    data.active = "phone".into();
    assert!(reviewed(&mut data, "a", route).is_err());
    data.active = "a".into();
    let current = data.hosts[0].config.clone();
    let mut changed = current.clone();
    changed.user = "other".into();
    hosts::save(&mut data, changed, false).unwrap();
    hosts::save(&mut data, current.clone(), false).unwrap();
    assert!(!reviewed(&mut data, "a", route).unwrap().docker_read_sudo);
    reviewed(&mut data, "a", route).unwrap().docker_read_sudo = true;
    hosts::set_password(
        &mut data,
        &current,
        Some("pin"),
        Some(Zeroizing::new("fixture".into())),
    )
    .unwrap();
    assert!(!reviewed(&mut data, "a", route).unwrap().docker_read_sudo);
}
