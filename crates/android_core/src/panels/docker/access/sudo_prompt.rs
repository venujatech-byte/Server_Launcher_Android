//! Exactly one user-approved, read-only Docker version check after direct
//! socket denial. No credential is sent unless the private stderr prompt
//! matches; no sudo-password bytes, prompts or raw output reach the UI.
use super::{ENGINE, Engine, Session, owner_error, parse, query, socket_denied};
use crate::{
    ssh::{RemoteError, scoped},
    store::{HostConfig, sudo_credential, typed_ssh_password},
};
use russh::ChannelMsg;
use std::{
    sync::{
        Arc, Weak,
        atomic::{AtomicBool, Ordering},
    },
    time::{Duration, Instant},
};
use tokio::sync::watch;
use zeroize::Zeroizing;

const STDOUT_LIMIT: usize = 4096;
const PROBE_LIMIT: Duration = Duration::from_secs(12);
const SAVED_REVIEW_LIMIT: Duration = Duration::from_secs(120);

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum DockerSudoProbe {
    Direct,
    WithoutPassword,
    WithPassword,
}

struct Prompt {
    expected: String,
    matched: usize,
}

impl Prompt {
    fn new() -> Result<Self, RemoteError> {
        let mut nonce = [0u8; 16];
        getrandom::fill(&mut nonce).map_err(|_| RemoteError::Failed)?;
        let token = nonce
            .iter()
            .map(|byte| format!("{byte:02x}"))
            .collect::<String>();
        Ok(Self {
            expected: format!("LauncherSudo-{token}:"),
            matched: 0,
        })
    }

    fn feed(&mut self, part: &[u8]) -> Result<bool, RemoteError> {
        let left = self
            .expected
            .as_bytes()
            .get(self.matched..)
            .ok_or(RemoteError::Failed)?;
        if part.is_empty() || !left.starts_with(part) {
            return Err(RemoteError::Permission);
        }
        self.matched += part.len();
        Ok(self.matched == self.expected.len())
    }

    fn command(&self) -> Result<String, RemoteError> {
        let read = query(Engine, "")?.ok_or(RemoteError::Failed)?;
        if !read.starts_with(ENGINE) {
            return Err(RemoteError::Failed);
        }
        Ok(read.replacen(
            "exec docker --host unix:///var/run/docker.sock",
            &format!(
                "exec sudo -k -S -p '{}' -- docker --host unix:///var/run/docker.sock",
                self.expected
            ),
            1,
        ))
    }
}

/// One read-only test, tied to the exact native session and saved slot
/// displayed for this review. No password is stored in the object.
#[derive(uniffi::Object)]
pub struct SavedDockerSudoTest {
    session: Weak<Session>,
    review: sudo_credential::Review,
    issued: Instant,
    used: AtomicBool,
}

impl SavedDockerSudoTest {
    fn new(session: &Arc<Session>, review: sudo_credential::Review) -> Arc<Self> {
        Arc::new(Self {
            session: Arc::downgrade(session),
            review,
            issued: Instant::now(),
            used: AtomicBool::new(false),
        })
    }
}

#[uniffi::export]
impl SavedDockerSudoTest {
    pub async fn run(self: Arc<Self>) -> Result<DockerSudoProbe, RemoteError> {
        if self.used.swap(true, Ordering::AcqRel) {
            return Err(RemoteError::Trust);
        }
        let session = self.session.upgrade().ok_or(RemoteError::Offline)?;
        session.docker_sudo_once(Password::Saved(self)).await
    }
}

enum Password {
    Temporary(Option<Zeroizing<Vec<u8>>>),
    Saved(Arc<SavedDockerSudoTest>),
}

impl Password {
    fn check(&self, session: &Session) -> Result<(), RemoteError> {
        if !session.connected() {
            return Err(RemoteError::Trust);
        }
        if let Self::Saved(approval) = self
            && (approval.issued.elapsed() >= SAVED_REVIEW_LIMIT
                || !approval.review.current(session))
        {
            return Err(RemoteError::Trust);
        }
        Ok(())
    }

    fn watch(&self) -> Option<watch::Receiver<()>> {
        match self {
            Self::Temporary(_) => None,
            Self::Saved(approval) => Some(approval.review.watch()),
        }
    }

    fn take(&mut self, session: &Session) -> Result<Zeroizing<Vec<u8>>, RemoteError> {
        self.check(session)?;
        match self {
            Self::Temporary(password) => password.take().ok_or(RemoteError::Permission),
            Self::Saved(approval) => approval.review.secret(session).map_err(owner_error),
        }
    }
}

async fn slot_changed(changes: Option<watch::Receiver<()>>) {
    if let Some(mut changes) = changes {
        let _ = changes.changed().await;
    } else {
        std::future::pending::<()>().await;
    }
}

#[uniffi::export]
impl Session {
    /// Inspect the saved slot through the open vault, without opening an SSH channel.
    /// The review retains no credential. Only a matching prompt permits separate
    /// Keystore unwrap or copying password bytes out of the vault for the test.
    pub fn prepare_saved_docker_sudo_test(
        self: Arc<Self>,
        config: HostConfig,
        fingerprint: String,
    ) -> Result<Option<Arc<SavedDockerSudoTest>>, RemoteError> {
        Ok(sudo_credential::Review::prepare(&self, config, fingerprint)
            .map_err(owner_error)?
            .map(|review| SavedDockerSudoTest::new(&self, review)))
    }

    /// Temporary password only. The former implicit saved selector is rejected.
    pub async fn test_docker_sudo_password(
        self: Arc<Self>,
        password: Option<Vec<u8>>,
    ) -> Result<DockerSudoProbe, RemoteError> {
        let password = Zeroizing::new(password.ok_or(RemoteError::Permission)?);
        typed_ssh_password(&password).map_err(owner_error)?;
        self.docker_sudo_once(Password::Temporary(Some(password)))
            .await
    }
}

impl Session {
    #[cfg(test)]
    pub(crate) fn prepare_saved_docker_sudo_fixture(
        self: &Arc<Self>,
        fixture: &Arc<sudo_credential::Fixture>,
    ) -> Option<Arc<SavedDockerSudoTest>> {
        fixture
            .prepare(self)
            .map(|review| SavedDockerSudoTest::new(self, review))
    }

    async fn docker_sudo_once(
        self: Arc<Self>,
        password: Password,
    ) -> Result<DockerSudoProbe, RemoteError> {
        password.check(&self)?;
        let changes = password.watch();
        scoped(async move {
            tokio::select! {
                biased;
                _ = self.until_retired() => Err(RemoteError::Offline),
                _ = slot_changed(changes) => Err(RemoteError::Trust),
                result = self.docker_sudo_checked(password) => result,
            }
        })
        .await
        .map_err(|_| RemoteError::Offline)?
    }

    async fn docker_sudo_checked(
        self: &Arc<Self>,
        password: Password,
    ) -> Result<DockerSudoProbe, RemoteError> {
        password.check(self)?;
        let engine = query(Engine, "")?.ok_or(RemoteError::Failed)?;
        let direct = self.clone().read_streams_status(engine).await?;
        password.check(self)?;
        if !socket_denied(&direct) {
            let output = direct.checked()?;
            if parse(Engine, &output.stdout, &output.stderr)?.is_empty() {
                return Err(RemoteError::Failed);
            }
            return Ok(DockerSudoProbe::Direct);
        }
        tokio::time::timeout(PROBE_LIMIT, self.docker_password_probe(password))
            .await
            .unwrap_or(Err(RemoteError::Offline))
    }

    async fn docker_password_probe(
        &self,
        mut password: Password,
    ) -> Result<DockerSudoProbe, RemoteError> {
        let mut prompt = Prompt::new()?;
        let command = prompt.command()?;
        let mut channel = self
            .handle
            .channel_open_session()
            .await
            .map_err(|_| RemoteError::Offline)?;
        password.check(self)?;
        channel
            .exec(true, command.as_bytes())
            .await
            .map_err(|_| RemoteError::Failed)?;
        let mut sent = false;
        let mut stdout = Zeroizing::new(Vec::new());
        let mut status = None;
        while let Some(msg) = channel.wait().await {
            match msg {
                ChannelMsg::Data { data } => {
                    if (!sent && prompt.matched != 0)
                        || stdout.len().saturating_add(data.len()) > STDOUT_LIMIT
                    {
                        return Err(RemoteError::Failed);
                    }
                    stdout.extend_from_slice(&data);
                }
                ChannelMsg::ExtendedData { data, ext: 1 }
                    if !sent && stdout.is_empty() && status.is_none() =>
                {
                    if !prompt.feed(&data)? {
                        continue;
                    }
                    let secret = password.take(self)?;
                    let mut line = Zeroizing::new(Vec::with_capacity(secret.len() + 1));
                    line.extend_from_slice(&secret);
                    line.push(b'\n');
                    drop(secret);
                    password.check(self)?;
                    channel
                        .data(line.as_slice())
                        .await
                        .map_err(|_| RemoteError::Offline)?;
                    drop(line);
                    channel.eof().await.map_err(|_| RemoteError::Offline)?;
                    sent = true;
                }
                ChannelMsg::ExtendedData { .. } => return Err(RemoteError::Permission),
                ChannelMsg::ExitStatus { exit_status } => {
                    if status.replace(exit_status).is_some() {
                        return Err(RemoteError::Failed);
                    }
                }
                ChannelMsg::Failure | ChannelMsg::ExitSignal { .. } => {
                    return Err(RemoteError::Failed);
                }
                ChannelMsg::Close => break,
                _ => {}
            }
        }
        password.check(self)?;
        if status != Some(0) || (!sent && prompt.matched != 0) {
            return Err(RemoteError::Permission);
        }
        let text = std::str::from_utf8(&stdout).map_err(|_| RemoteError::Failed)?;
        if parse(Engine, text, "")?.is_empty() {
            return Err(RemoteError::Failed);
        }
        Ok(if sent {
            DockerSudoProbe::WithPassword
        } else {
            DockerSudoProbe::WithoutPassword
        })
    }
}

#[test]
fn prompt_requires_exact_prefix_and_all_frames_before_password() {
    let mut prompt = Prompt {
        expected: "LauncherSudo-fixture:".into(),
        matched: 0,
    };
    assert!(prompt.feed(b"Password:").is_err());
    assert!(!prompt.feed(b"Launcher").unwrap());
    assert!(prompt.feed(b"Sudo-fixture:\n").is_err());
    assert!(!prompt.feed(b"Sudo-").unwrap());
    assert!(prompt.feed(b"fixture:").unwrap());
    assert!(prompt.feed(b"again").is_err());
    let command = prompt.command().unwrap();
    assert!(command.contains(
        "sudo -k -S -p 'LauncherSudo-fixture:' -- docker --host unix:///var/run/docker.sock version"
    ));
}
