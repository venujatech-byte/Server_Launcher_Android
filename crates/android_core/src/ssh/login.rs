//! Session admission. A typed credential exists for one exact, already pinned
//! route; neither the profile nor any stored identity is ever modified.
use super::*;
use russh::keys::{PrivateKey, PrivateKeyWithHashAlg};
use tailscale::TailscaleCheck;
use zeroize::Zeroizing;

#[cfg(test)]
mod lab;

enum Login {
    Saved(HostConfig, String),
    AutomaticSaved(HostConfig, String, Option<store::HostAutoMode>),
    Password(HostConfig, String, Zeroizing<String>),
    Tailscale(HostConfig, String, Box<dyn TailscaleCheck>, bool),
}

#[uniffi::export]
pub async fn connect_saved(
    config: HostConfig,
    fingerprint: String,
) -> Result<Arc<Session>, RemoteError> {
    connect(Login::Saved(config, fingerprint)).await
}

#[uniffi::export]
pub async fn connect_saved_automatically(
    config: HostConfig,
    fingerprint: String,
    expected_mode: Option<store::HostAutoMode>,
) -> Result<Arc<Session>, RemoteError> {
    connect(Login::AutomaticSaved(config, fingerprint, expected_mode)).await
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

#[uniffi::export]
pub async fn connect_tailscale(
    config: HostConfig,
    fingerprint: String,
    challenge: Box<dyn TailscaleCheck>,
) -> Result<Arc<Session>, RemoteError> {
    if config.port != 22 {
        return Err(Trust);
    }
    connect(Login::Tailscale(config, fingerprint, challenge, false)).await
}

#[uniffi::export]
pub async fn connect_tailscale_automatically(
    config: HostConfig,
    fingerprint: String,
    challenge: Box<dyn TailscaleCheck>,
) -> Result<Arc<Session>, RemoteError> {
    if config.port != 22 {
        return Err(Trust);
    }
    connect(Login::Tailscale(config, fingerprint, challenge, true)).await
}

fn typed_password(bytes: Vec<u8>) -> Result<Zeroizing<String>, RemoteError> {
    let bytes = Zeroizing::new(bytes);
    let text = store::typed_ssh_password(&bytes).map_err(|_| Denied)?;
    Ok(Zeroizing::new(text.to_owned()))
}

async fn connect(request: Login) -> Result<Arc<Session>, RemoteError> {
    let epoch = store::vault_epoch();
    scoped(async move {
        let (h, active) = match &request {
            Login::Saved(cfg, pin) => store::login(cfg, pin, store::RouteAuth::Saved),
            Login::AutomaticSaved(cfg, pin, mode) => store::login(
                cfg,
                pin,
                store::RouteAuth::Automatic(store::Automatic::Saved(*mode)),
            ),
            Login::Password(cfg, pin, _) => store::login(cfg, pin, store::RouteAuth::OneOff),
            Login::Tailscale(cfg, pin, _, automatic) => store::login(
                cfg,
                pin,
                if *automatic {
                    store::RouteAuth::Automatic(store::Automatic::Tailscale)
                } else {
                    store::RouteAuth::OneOff
                },
            ),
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
    let mut verify = Verify::require_pin(cfg.strict, h.fingerprint)?;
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
    let check = matches!(&request, Login::Tailscale(..)).then(|| {
        let (banners, attempt) = tailscale::check();
        verify.check = Some(banners);
        attempt
    });
    let open = async {
        let options = Arc::new(options);
        let connection = if check.is_some() {
            let endpoints = tailscale::resolve(&cfg.address).await?;
            // The connector tries another endpoint only on a TCP connect error,
            // before SSH verification or authentication starts.
            client::connect(options, endpoints.as_slice(), verify).await
        } else {
            client::connect(options, (cfg.address.as_str(), cfg.port), verify).await
        };
        connection.map_err(|e| match e {
            russh::Error::UnknownKey => Trust,
            _ => Offline,
        })
    };
    let mut handle = tokio::time::timeout(Duration::from_secs(5), open)
        .await
        .map_err(|_| Offline)??;
    let latency_ms = at.elapsed().as_millis() as u64;
    if !store::active(&active, &cfg.id) {
        return Err(Trust);
    }
    let wait_seconds = if check.is_some() { 180 } else { 8 };
    let authenticate = async {
        // Tailscale SSH identifies the peer through its tailnet connection.
        // This method never supplies an SSH key or password, even on rejection.
        let value = match request {
            Login::Tailscale(_, _, challenge, _) => {
                return tailscale::wait(
                    handle.authenticate_none(cfg.user),
                    check.ok_or(Offline)?,
                    challenge,
                    &active,
                    &cfg.id,
                )
                .await;
            }
            Login::Password(_, _, secret) => Some(secret),
            Login::Saved(..) | Login::AutomaticSaved(..) if cfg.password_auth => {
                Some(h.password.ok_or(Missing)?)
            }
            Login::Saved(..) | Login::AutomaticSaved(..) => None,
        };
        if let Some(mut value) = value {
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
    if !tokio::time::timeout(Duration::from_secs(wait_seconds), authenticate)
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
        terminal_leases: Default::default(),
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
