use crate::{
    RUNTIME,
    store::{self, HostConfig, VaultError},
};
use russh::{
    client,
    keys::{HashAlg, PublicKeyOrCertificate},
};
use std::{
    sync::{Arc, OnceLock},
    time::{Duration, Instant},
};

// Dropping a Tokio JoinHandle detaches its task. UniFFI drops this future on Kotlin cancellation.
pub(crate) async fn scoped<T: Send + 'static>(
    work: impl Future<Output = T> + Send + 'static,
) -> Result<T, tokio::task::JoinError> {
    struct Cancel(tokio::task::AbortHandle);
    impl Drop for Cancel {
        fn drop(&mut self) {
            self.0.abort();
        }
    }
    let task = RUNTIME.spawn(work);
    let _cancel = Cancel(task.abort_handle());
    task.await
}

#[test]
fn cancellation_drops_outstanding_work() {
    RUNTIME.block_on(async {
        let (started, ready) = tokio::sync::oneshot::channel();
        let (held, released) = tokio::sync::oneshot::channel::<()>();
        let caller = tokio::spawn(scoped(async move {
            let _held = held;
            started.send(()).unwrap();
            std::future::pending::<()>().await;
        }));
        ready.await.unwrap();
        caller.abort();
        assert!(
            tokio::time::timeout(Duration::from_secs(2), released)
                .await
                .unwrap()
                .is_err()
        );
        assert_eq!(scoped(async { 1 }).await.unwrap(), 1);
    });
}

#[derive(Clone, uniffi::Record)]
pub struct HostKey {
    pub fingerprint: String,
    pub algorithm: String,
    pub previous: Option<String>,
    pub latency_ms: u64,
}

#[derive(uniffi::Object)]
pub struct Inspection {
    host: HostConfig,
    key: HostKey,
    at: Instant,
}

#[uniffi::export]
impl Inspection {
    pub fn key_info(&self) -> HostKey {
        self.key.clone()
    }

    pub fn trust_and_save(&self, replace: bool) -> Result<(), VaultError> {
        if self.at.elapsed() > Duration::from_secs(300) {
            return Err(VaultError::Invalid);
        }
        store::trust(
            self.host.clone(),
            self.key.previous.as_deref(),
            &self.key.fingerprint,
            replace,
        )
    }
}

struct Review(Arc<OnceLock<(String, String)>>);

impl client::Handler for Review {
    type Error = russh::Error;
    async fn check_server_key(
        &mut self,
        key: &PublicKeyOrCertificate,
    ) -> Result<bool, Self::Error> {
        if let PublicKeyOrCertificate::PublicKey { key, .. } = key {
            let _ = self.0.set((
                key.fingerprint(HashAlg::Sha256).to_string(),
                key.algorithm().to_string(),
            ));
        }
        Ok(false) // A review handshake never authenticates or executes commands.
    }
}

#[uniffi::export]
pub async fn inspect_host(host: HostConfig) -> Result<Option<Arc<Inspection>>, VaultError> {
    host.validate()?;
    scoped(async move {
        static LIMIT: tokio::sync::Semaphore = tokio::sync::Semaphore::const_new(4);
        let _permit = LIMIT.acquire().await.map_err(|_| VaultError::Locked)?;
        let previous = store::saved_key(&host)?;
        let seen = Arc::new(OnceLock::new());
        let at = Instant::now();
        let connect = client::connect(
            Arc::default(),
            (host.address.as_str(), host.port),
            Review(seen.clone()),
        );
        if !matches!(
            tokio::time::timeout(Duration::from_secs(5), connect).await,
            Ok(Err(russh::Error::UnknownKey))
        ) {
            return Ok(None);
        }
        Ok(seen.get().map(|(fingerprint, algorithm)| {
            Arc::new(Inspection {
                host,
                at,
                key: HostKey {
                    fingerprint: fingerprint.clone(),
                    algorithm: algorithm.clone(),
                    previous,
                    latency_ms: at.elapsed().as_millis() as u64,
                },
            })
        }))
    })
    .await
    .map_err(|_| VaultError::Locked)?
}

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum RemoteError {
    #[error("Unlock required")]
    Locked,
    #[error("Check host key")]
    Trust,
    #[error("Missing identity")]
    Missing,
    #[error("Authentication rejected")]
    Denied,
    #[error("SSH connection failed")]
    Offline,
    #[error("Remote command failed")]
    Failed,
    #[error("Permission denied")]
    Permission,
}
use RemoteError::*;
use russh::{
    ChannelMsg,
    keys::{PrivateKey, PrivateKeyWithHashAlg},
};

pub(crate) struct Verify {
    pin: String,
}

impl Verify {
    // Legacy unchecked profiles must be reviewed before any credentials are sent.
    fn require_pin(strict: bool, pin: Option<String>) -> Result<Self, RemoteError> {
        let pin = pin.filter(|p| strict && !p.is_empty()).ok_or(Trust)?;
        Ok(Self { pin })
    }

    fn accepts(&self, fingerprint: &str) -> bool {
        self.pin == fingerprint
    }
}
impl client::Handler for Verify {
    type Error = russh::Error;
    async fn check_server_key(
        &mut self,
        key: &PublicKeyOrCertificate,
    ) -> Result<bool, Self::Error> {
        Ok(match key {
            PublicKeyOrCertificate::PublicKey { key, .. } => {
                self.accepts(&key.fingerprint(HashAlg::Sha256).to_string())
            }
            _ => false,
        })
    }
}

#[derive(uniffi::Object)]
pub struct Session {
    pub(crate) handle: client::Handle<Verify>,
    latency_ms: u64,
}

#[uniffi::export]
pub async fn connect_saved(id: String) -> Result<Arc<Session>, RemoteError> {
    scoped(async move {
        let h = store::login(&id).map_err(|_| Locked)?;
        let cfg = h.config;
        let verify = Verify::require_pin(cfg.strict, h.fingerprint)?;
        let options = client::Config {
            keepalive_interval: (cfg.keepalive > 0)
                .then(|| Duration::from_secs(cfg.keepalive.into())),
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
        let authenticate = async {
            if cfg.password_auth {
                let mut value = h.password.ok_or(Missing)?;
                handle
                    .authenticate_password(cfg.user, std::mem::take(&mut *value))
                    .await
                    .map_err(|_| Denied)
            } else {
                let key = PrivateKey::from_bytes(&h.key.ok_or(Missing)?).map_err(|_| Missing)?;
                handle
                    .authenticate_publickey(
                        cfg.user,
                        PrivateKeyWithHashAlg::new(Arc::new(key), None),
                    )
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
        Ok(Arc::new(Session { handle, latency_ms }))
    })
    .await
    .map_err(|_| Offline)?
}

impl Session {
    async fn run(&self, command: &'static str) -> Result<String, RemoteError> {
        let mut channel = self
            .handle
            .channel_open_session()
            .await
            .map_err(|_| Offline)?;
        channel.exec(true, command).await.map_err(|_| Failed)?;
        channel.eof().await.map_err(|_| Failed)?;
        let mut out = Vec::new();
        let mut status = None;
        let mut permission = false;
        while let Some(msg) = channel.wait().await {
            match msg {
                ChannelMsg::Data { data } => {
                    if out.len() + data.len() > 1024 * 1024 {
                        return Err(Failed);
                    }
                    out.extend_from_slice(&data);
                }
                ChannelMsg::ExtendedData { data, .. } => {
                    let text = String::from_utf8_lossy(&data).to_ascii_lowercase();
                    permission |= [
                        "permission denied",
                        "authentication required",
                        "access denied",
                        "not authorized",
                    ]
                    .iter()
                    .any(|s| text.contains(s));
                }
                ChannelMsg::ExitStatus { exit_status } => status = Some(exit_status),
                ChannelMsg::Close => break,
                _ => {}
            }
        }
        if status != Some(0) {
            return Err(if permission { Permission } else { Failed });
        }
        String::from_utf8(out).map_err(|_| Failed)
    }

    pub(crate) async fn exec(
        self: Arc<Self>,
        command: &'static str,
    ) -> Result<String, RemoteError> {
        scoped(async move {
            tokio::time::timeout(Duration::from_secs(10), self.run(command))
                .await
                .map_err(|_| Offline)?
        })
        .await
        .map_err(|_| Offline)?
    }
}

const SUMMARY: &str = r#"grep '^PRETTY_NAME=' /etc/os-release 2>/dev/null
awk '{print "uptime=" int($1)}' /proc/uptime 2>/dev/null
logins=$(who 2>/dev/null) && printf '%s\n' "$logins" | awk 'NF {n++} END {print "sessions=" n+0}'
units=$(systemctl list-units --type=service --state=running --no-legend --no-pager 2>/dev/null) && printf '%s\n' "$units" | awk 'NF {n++} END {print "services=" n+0}'
true"#;

#[derive(uniffi::Record)]
pub struct Summary {
    pub os: Option<String>,
    pub seconds: Option<u64>,
    pub services: Option<u32>,
    pub sessions: Option<u32>,
    pub latency_ms: u64,
}

fn parse_summary(text: &str, latency_ms: u64) -> Summary {
    let field = |prefix: &str| text.lines().find_map(|l| l.strip_prefix(prefix));
    let os = field("PRETTY_NAME=")
        .map(|s| s.trim_matches(['"', '\'']))
        .filter(|s| s.len() <= 120 && !s.is_empty() && !s.contains(char::is_control))
        .map(str::to_owned);
    Summary {
        os,
        seconds: field("uptime=").and_then(|s| s.parse().ok()),
        sessions: field("sessions=").and_then(|s| s.parse().ok()),
        services: field("services=").and_then(|s| s.parse().ok()),
        latency_ms,
    }
}

#[uniffi::export]
impl Session {
    pub async fn summary(self: Arc<Self>) -> Result<Summary, RemoteError> {
        let ms = self.latency_ms;
        let out = match self.exec(SUMMARY).await {
            Ok(value) => value,
            Err(Failed) => String::new(),
            Err(e) => return Err(e),
        };
        Ok(parse_summary(&out, ms))
    }

    pub fn connected(&self) -> bool {
        !self.handle.is_closed()
    }
}

#[test]
fn strict_pin_and_summary() {
    for (strict, pin) in [
        (false, None),
        (false, Some("legacy".into())),
        (true, None),
        (true, Some(String::new())),
    ] {
        assert!(matches!(Verify::require_pin(strict, pin), Err(Trust)));
    }
    let policy = Verify::require_pin(true, Some("saved".into())).unwrap();
    assert!(policy.accepts("saved"));
    assert!(!policy.accepts("changed"));
    let stats = parse_summary(
        "PRETTY_NAME=\"Debian 12\"\nuptime=1234\nsessions=2\nservices=0",
        7,
    );
    assert_eq!(stats.os.as_deref(), Some("Debian 12"));
    assert_eq!(stats.seconds, Some(1234));
    assert_eq!(stats.services, Some(0));
    assert_eq!(stats.sessions, Some(2));
    assert!(parse_summary("", 0).sessions.is_none());
    assert!(parse_summary("uptime=-1", 0).seconds.is_none());
}

fn parse_folders(output: &str) -> Vec<String> {
    output
        .split_terminator('\0')
        .filter(|p| p.starts_with('/') && p.len() <= 4096 && !p.contains(char::is_control))
        .take(512)
        .map(str::to_owned)
        .collect()
}

#[uniffi::export]
impl Session {
    pub async fn folders(self: Arc<Self>) -> Result<Vec<String>, RemoteError> {
        let output = self
            .exec(r#"find "$HOME" -maxdepth 2 -type d -print0"#)
            .await?;
        let paths = parse_folders(&output);
        if paths.is_empty() {
            Err(Failed)
        } else {
            Ok(paths)
        }
    }
}

#[test]
fn folder_boundaries() {
    assert_eq!(
        parse_folders("/home/user\0/home/user/two words\0invalid\0/line\nbreak\0/東京\0"),
        ["/home/user", "/home/user/two words", "/東京"]
    );
}
