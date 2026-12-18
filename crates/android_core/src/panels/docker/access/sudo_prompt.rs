//! Exactly one user-approved, read-only Docker version check after direct
//! socket denial. No credential is sent unless the private stderr prompt
//! matches; no sudo-password bytes, prompts or raw output reach the UI.
use super::{ENGINE, Engine, Session, owner_error, parse, query, socket_denied};
use crate::{
    ssh::{RemoteError, scoped},
    store::{sudo_credential, typed_ssh_password},
};
use russh::ChannelMsg;
use std::{sync::Arc, time::Duration};
use zeroize::Zeroizing;

const STDOUT_LIMIT: usize = 4096;
const PROBE_LIMIT: Duration = Duration::from_secs(12);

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

#[uniffi::export]
impl Session {
    /// An explicit foreground review is required. None means use only the
    /// separately opted-in vault sudo password on this exact SSH route.
    /// Some is a one-shot sudo password, never persisted or reused.
    /// This tests access; it does not grant reusable elevated Docker access.
    pub async fn test_docker_sudo_password(
        self: Arc<Self>,
        password: Option<Vec<u8>>,
    ) -> Result<DockerSudoProbe, RemoteError> {
        let password = password.map(Zeroizing::new);
        if let Some(bytes) = &password {
            typed_ssh_password(bytes).map_err(owner_error)?;
        }
        let engine = query(Engine, "")?.ok_or(RemoteError::Failed)?;
        let direct = self.clone().read_streams_status(engine).await?;
        if !socket_denied(&direct) {
            let output = direct.checked()?;
            if parse(Engine, &output.stdout, &output.stderr)?.is_empty() {
                return Err(RemoteError::Failed);
            }
            return Ok(DockerSudoProbe::Direct);
        }

        scoped(async move {
            tokio::select! {
                biased;
                _ = self.until_retired() => Err(RemoteError::Offline),
                result = tokio::time::timeout(PROBE_LIMIT,self.docker_password_probe(password)) => {
                    result.unwrap_or(Err(RemoteError::Offline))
                }
            }
        })
        .await
        .map_err(|_| RemoteError::Offline)?
    }
}

impl Session {
    async fn docker_password_probe(
        &self,
        mut password: Option<Zeroizing<Vec<u8>>>,
    ) -> Result<DockerSudoProbe, RemoteError> {
        let mut prompt = Prompt::new()?;
        let command = prompt.command()?;
        let mut channel = self
            .handle
            .channel_open_session()
            .await
            .map_err(|_| RemoteError::Offline)?;
        if !self.connected() {
            return Err(RemoteError::Trust);
        }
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
                    if !self.connected() {
                        return Err(RemoteError::Trust);
                    }
                    let secret = match password.take() {
                        Some(entered) => entered,
                        None => sudo_credential::for_session(self)
                            .map_err(owner_error)?
                            .ok_or(RemoteError::Permission)?,
                    };
                    if !self.connected() {
                        return Err(RemoteError::Trust);
                    }
                    let mut line = Zeroizing::new(Vec::with_capacity(secret.len() + 1));
                    line.extend_from_slice(&secret);
                    line.push(b'\n');
                    drop(secret);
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
        if status != Some(0) || (!sent && prompt.matched != 0) || !self.connected() {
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
