//! Saved SSH profiles, pin reviews and session admission.
use super::*;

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
    let id = save(data, host, true)?;
    data.hosts
        .iter_mut()
        .find(|h| h.config.id == id)
        .ok_or(Invalid)?
        .fingerprint = Some(candidate.to_owned());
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
