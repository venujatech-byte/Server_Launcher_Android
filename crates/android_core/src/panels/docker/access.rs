//! Only fixed local-socket read-only Docker commands may use remembered sudo.
//! Scope is the live, pinned SSH session and its encrypted vault entry.
mod sudo_prompt;
use super::{ENGINE, Engine, parse, query};
use crate::{
    ssh::{RemoteError, Session},
    store::{VaultError, docker_access},
    tasks::TaskResult,
};
use std::sync::Arc;

fn socket_denied(result: &TaskResult) -> bool {
    result.exit_code != 0 && !result.truncated && result.stderr.lines().any(|line| {
        let line = line.to_ascii_lowercase();
        let socket = line.contains("unix:///var/run/docker.sock")
            || line.contains("dial unix /var/run/docker.sock:");
        socket && (line.contains("connect: permission denied")
            || line.starts_with("permission denied while trying to connect to the docker daemon socket at unix:///var/run/docker.sock"))
    })
}

fn elevated(command: &str) -> Option<String> {
    if !command.starts_with(ENGINE) {
        return None;
    }
    Some(command.replacen(
        "exec docker --host unix:///var/run/docker.sock",
        "exec sudo -n -- docker --host unix:///var/run/docker.sock",
        1,
    ))
}

fn owner_error(error: VaultError) -> RemoteError {
    match error {
        VaultError::Invalid => RemoteError::Trust,
        VaultError::Locked => RemoteError::Locked,
        _ => RemoteError::Failed,
    }
}

pub(in crate::panels) async fn read(
    session: Arc<Session>,
    command: String,
    allow_sudo: bool,
) -> Result<TaskResult, RemoteError> {
    if !allow_sudo {
        return session.read_streams(command).await;
    }
    let direct = session.clone().read_streams_status(command.clone()).await?;
    if !socket_denied(&direct) {
        return direct.checked();
    }
    if !docker_access::remembered(&session).map_err(owner_error)? {
        return Err(RemoteError::DockerSocketDenied);
    }
    let sudo = elevated(&command).ok_or(RemoteError::Failed)?;
    session.read_streams(sudo).await
}

#[uniffi::export]
impl Session {
    pub fn docker_read_sudo_remembered(&self) -> Result<bool, RemoteError> {
        docker_access::remembered(self).map_err(owner_error)
    }

    pub fn forget_docker_read_sudo(&self) -> Result<(), RemoteError> {
        docker_access::set(self, false).map_err(owner_error)
    }

    /// Called only after explicit foreground review. Reprove direct denial and
    /// save consent only after the same socket returns valid Docker version data.
    pub async fn approve_docker_read_sudo(self: Arc<Self>) -> Result<bool, RemoteError> {
        let engine = query(Engine, "")?.ok_or(RemoteError::Failed)?;
        let direct = self.clone().read_streams_status(engine.clone()).await?;
        if !socket_denied(&direct) {
            direct.checked()?;
            return Ok(false);
        }
        let output = self
            .clone()
            .read_streams(elevated(&engine).ok_or(RemoteError::Failed)?)
            .await?;
        if parse(Engine, &output.stdout, &output.stderr)?.is_empty() {
            return Err(RemoteError::Failed);
        }
        docker_access::set(&self, true).map_err(owner_error)?;
        Ok(true)
    }
}

#[test]
fn requires_the_fixed_socket_permission_error_before_a_sudo_probe() {
    for (stderr, expected) in [
        (
            "permission denied while trying to connect to the docker daemon socket at unix:///var/run/docker.sock: Get \"http://%2Fvar%2Frun%2Fdocker.sock/v1.48/version\": dial unix /var/run/docker.sock: connect: permission denied",
            true,
        ),
        (
            "Get version: dial unix /var/run/docker.sock: connect: permission denied",
            true,
        ),
        (
            "Cannot connect to the Docker daemon at unix:///var/run/docker.sock. Is the docker daemon running?",
            false,
        ),
        ("sh: docker: not found", false),
        ("permission denied: registry.example", false),
        ("sudo: a password is required", false),
        (
            "dial unix /run/user/1000/docker.sock: connect: permission denied",
            false,
        ),
        (
            "unix:///var/run/docker.sock: authorization plugin rejected request",
            false,
        ),
    ] {
        let mut result = TaskResult {
            stdout: String::new(),
            stderr: stderr.into(),
            exit_code: 1,
            truncated: false,
        };
        assert_eq!(socket_denied(&result), expected);
        result.exit_code = 0;
        assert!(!socket_denied(&result));
        result.exit_code = 1;
        result.truncated = true;
        assert!(!socket_denied(&result));
    }
    let command = query(Engine, "").unwrap().unwrap();
    let derived = elevated(&command).unwrap();
    assert_eq!(
        derived,
        command.replacen("exec docker", "exec sudo -n -- docker", 1)
    );
    assert!(elevated("docker version").is_none());
    assert!(!derived.contains("sudo -S"));
}
