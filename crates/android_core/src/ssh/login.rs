//! Session admission. A typed credential exists for one exact, already pinned
//! route; neither the profile nor any stored identity is ever modified.
use super::*;
use russh::keys::{PrivateKey, PrivateKeyWithHashAlg};
use zeroize::Zeroizing;

enum Login {
    Saved(String),
    Password(HostConfig, String, Zeroizing<String>),
}

#[uniffi::export]
pub async fn connect_saved(id: String) -> Result<Arc<Session>, RemoteError> {
    connect(Login::Saved(id)).await
}

#[uniffi::export]
pub async fn connect_with_password(
    config: HostConfig,
    fingerprint: String,
    password: Vec<u8>,
) -> Result<Arc<Session>, RemoteError> {
    let secret = typed_password(password)?;
    if !config.password_auth {
        return Err(Trust);
    }
    connect(Login::Password(config, fingerprint, secret)).await
}

fn typed_password(bytes: Vec<u8>) -> Result<Zeroizing<String>, RemoteError> {
    let bytes = Zeroizing::new(bytes);
    if !(1..=4096).contains(&bytes.len()) {
        return Err(Denied);
    }
    let text = std::str::from_utf8(&bytes).map_err(|_| Denied)?;
    if text.contains(char::is_control) {
        return Err(Denied);
    }
    Ok(Zeroizing::new(text.to_owned()))
}

async fn connect(request: Login) -> Result<Arc<Session>, RemoteError> {
    let epoch = store::vault_epoch();
    scoped(async move {
        let (h, active) = match &request {
            Login::Saved(id) => store::login(id, None),
            Login::Password(cfg, pin, _) => store::login(&cfg.id, Some((cfg, pin))),
        }
        .map_err(|error| match error {
            VaultError::Invalid => Trust,
            _ => Locked,
        })?;
        if store::vault_epoch() != epoch {
            return Err(Trust);
        }
        let mut revoked = active.clone();
        tokio::select! {
            biased;
            _ = revoked.changed() => Err(Trust),
            session = establish(request, h, active) => session,
        }
    })
    .await
    .map_err(|_| Offline)?
}

async fn establish(
    request: Login,
    h: store::Entry,
    active: store::RouteLease,
) -> Result<Arc<Session>, RemoteError> {
    let cfg = h.config;
    let verify = Verify::require_pin(cfg.strict, h.fingerprint)?;
    let route = format!(
        "{}@[{}]:{}\n{}",
        cfg.user, cfg.address, cfg.port, verify.pin
    );
    let options = client::Config {
        keepalive_interval: (cfg.keepalive > 0).then(|| Duration::from_secs(cfg.keepalive.into())),
        inactivity_timeout: Some(Duration::from_secs(180)),
        ..Default::default()
    };
    let at = Instant::now();
    let mut handle = tokio::time::timeout(
        Duration::from_secs(5),
        client::connect(Arc::new(options), (cfg.address.as_str(), cfg.port), verify),
    )
    .await
    .map_err(|_| Offline)?
    .map_err(|e| {
        if matches!(e, russh::Error::UnknownKey) {
            Trust
        } else {
            Offline
        }
    })?;
    let latency_ms = at.elapsed().as_millis() as u64;
    if !store::active(&active, &cfg.id) {
        return Err(Trust);
    }
    let authenticate = async {
        if cfg.password_auth {
            let mut value = match request {
                Login::Saved(_) => h.password.ok_or(Missing)?,
                Login::Password(_, _, secret) => secret,
            };
            handle
                .authenticate_password(cfg.user, std::mem::take(&mut *value))
                .await
                .map_err(|_| Denied)
        } else {
            let key = PrivateKey::from_bytes(&h.key.ok_or(Missing)?).map_err(|_| Missing)?;
            handle
                .authenticate_publickey(cfg.user, PrivateKeyWithHashAlg::new(Arc::new(key), None))
                .await
                .map_err(|_| Denied)
        }
    };
    if !tokio::time::timeout(Duration::from_secs(8), authenticate)
        .await
        .map_err(|_| Offline)??
        .success()
    {
        return Err(Denied);
    }
    if !store::active(&active, &cfg.id) {
        return Err(Trust);
    }
    Ok(Arc::new(Session {
        handle,
        latency_ms,
        route,
        workspace: cfg.id,
        active,
        retired: tokio::sync::watch::channel(false).0,
    }))
}

#[test]
fn typed_input_preserves_spaces_and_non_ascii_but_never_file_line_endings() {
    for valid in ["  ", "  café 東京  ", &"x".repeat(4096)] {
        assert_eq!(
            typed_password(valid.as_bytes().to_vec()).unwrap().as_str(),
            valid
        );
    }
    for invalid in [
        vec![],
        vec![0xff],
        vec![b'x'; 4097],
        b"x\n".to_vec(),
        b"\rx".to_vec(),
        b"\t".to_vec(),
        b"\0".to_vec(),
        "\u{0085}".as_bytes().to_vec(),
    ] {
        assert!(matches!(typed_password(invalid), Err(Denied)));
    }
}
