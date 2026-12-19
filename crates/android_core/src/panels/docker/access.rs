//! Only fixed local-socket read-only Docker commands may use remembered sudo.
//! Scope is the live, pinned SSH session and its encrypted vault entry.
mod sudo_prompt;
mod version_receipt;
use super::{ENGINE, Engine, disk_usage, parse, query};
use crate::{
    ssh::{RemoteError, Session},
    store::{VaultError, docker_access},
    tasks::TaskResult,
};
use std::sync::Arc;

fn socket_denied(result: &TaskResult) -> bool {
    if result.exit_code != 1 || result.truncated {
        return false;
    }
    // Docker CLI v29.1.2 omits the nested dial error for os.ErrPermission.
    const API_DENIED: &str = "permission denied while trying to connect to the docker API at unix:///var/run/docker.sock\n";
    if result.stderr == API_DENIED {
        return true;
    }

    const LEGACY: &str = "permission denied while trying to connect to the docker daemon socket at unix:///var/run/docker.sock";
    const DIAL: &str = "dial unix /var/run/docker.sock: connect: permission denied";
    const GET_PREFIX: &str = "get \"http://%2fvar%2frun%2fdocker.sock/";
    const GET_SUFFIX: &str = "\": dial unix /var/run/docker.sock: connect: permission denied";
    // A legacy line must be the whole diagnostic. A second failure, arbitrary
    // text after the preamble, or an unrelated endpoint is not approval evidence.
    let line = result.stderr.strip_suffix('\n').unwrap_or(&result.stderr);
    if line.contains(['\r', '\n']) {
        return false;
    }
    let line = line.to_ascii_lowercase();
    if matches!(line.as_str(), LEGACY | DIAL) || line.strip_prefix("get version: ") == Some(DIAL) {
        return true;
    }
    let Some(detail) = line
        .strip_prefix(LEGACY)
        .and_then(|rest| rest.strip_prefix(": "))
    else {
        return false;
    };
    detail == DIAL
        || detail
            .strip_prefix(GET_PREFIX)
            .and_then(|rest| rest.strip_suffix(GET_SUFFIX))
            .is_some_and(|path| {
                !path.is_empty() && path.bytes().all(|c| c.is_ascii_graphic() && c != b'"')
            })
}

fn elevated(command: &str) -> Option<String> {
    if !command.starts_with(ENGINE) {
        return None;
    }
    // -k applies to this command: ignore any cached authentication and
    // do not update it. It is never issued as a standalone timestamp reset.
    // -n prevents prompting when the host requires fresh authentication.
    Some(command.replacen(
        "exec docker --host unix:///var/run/docker.sock",
        "LC_ALL=C exec sudo -k -n -- docker --host unix:///var/run/docker.sock",
        1,
    ))
}

fn check_noninteractive(output: TaskResult) -> Result<TaskResult, RemoteError> {
    if output.exit_code == 1
        && !output.truncated
        && output.stdout.is_empty()
        && output.stderr == "sudo: a password is required\n"
    {
        return Err(RemoteError::DockerSudoPasswordRequired);
    }
    output.checked()
}

async fn read_status(
    session: Arc<Session>,
    command: String,
    original: &str,
) -> Result<TaskResult, RemoteError> {
    match disk_usage::deadline(original) {
        Some(deadline) => {
            session
                .read_streams_with_deadline(command, deadline, RemoteError::DockerDiskDeadline)
                .await
        }
        None => session.read_streams_status(command).await,
    }
}

async fn read_passwordless(
    session: Arc<Session>,
    command: &str,
) -> Result<TaskResult, RemoteError> {
    // Only called after the direct read has proved the exact socket denial.
    // A previously authorised read never reuses a sudo timestamp or password.
    let sudo = elevated(command).ok_or(RemoteError::Failed)?;
    check_noninteractive(read_status(session, sudo, command).await?)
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
    let direct = read_status(session.clone(), command.clone(), &command).await?;
    if !socket_denied(&direct) {
        return direct.checked();
    }
    if !docker_access::remembered(&session).map_err(owner_error)? {
        return Err(RemoteError::DockerSocketDenied);
    }
    read_passwordless(session, &command).await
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
        let output = read_passwordless(self.clone(), &engine).await?;
        if !version_receipt::has_server_version(&output.stdout)
            || parse(Engine, &output.stdout, &output.stderr)?.is_empty()
        {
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
            "permission denied while trying to connect to the Docker daemon socket at unix:///var/run/docker.sock",
            true,
        ),
        (
            "Permission denied while trying to connect to the Docker daemon socket at unix:///var/run/docker.sock: dial unix /var/run/docker.sock: connect: permission denied\n",
            true,
        ),
        (
            "permission denied while trying to connect to the Docker daemon socket at unix:///var/run/docker.sock: dial unix /var/run/docker.sock: connect: connection refused",
            false,
        ),
        (
            "permission denied while trying to connect to the Docker daemon socket at unix:///var/run/docker.sock: Get \"https://registry.test.invalid/v2/\": dial unix /var/run/docker.sock: connect: permission denied",
            false,
        ),
        (
            "Cannot connect to the Docker daemon\nGet version: dial unix /var/run/docker.sock: connect: permission denied\n",
            false,
        ),
        (
            "Get version: dial unix /var/run/docker.sock: connect: permission denied\nsh: docker: not found\n",
            false,
        ),
        (
            "Get version: dial unix /var/run/docker.sock: connect: permission denied\r\n",
            false,
        ),
        (
            "Cannot connect to the Docker daemon at unix:///var/run/docker.sock. Is the docker daemon running?",
            false,
        ),
        ("sh: docker: not found", false),
        ("permission denied: registry.example", false),
        (
            "permission denied while trying to connect to the docker daemon socket at unix:///var/run/docker.sock.other: connect: permission denied",
            false,
        ),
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
        result.exit_code = 2;
        assert!(!socket_denied(&result));
        result.exit_code = 1;
        result.truncated = true;
        assert!(!socket_denied(&result));
    }
    let command = query(Engine, "").unwrap().unwrap();
    let derived = elevated(&command).unwrap();
    assert_eq!(
        derived,
        command.replacen("exec docker", "LC_ALL=C exec sudo -k -n -- docker", 1)
    );
    assert!(elevated("docker version").is_none());
    assert!(!derived.contains("sudo -S"));
    assert_eq!(derived.matches("exec sudo -k -n -- docker").count(), 1);
}

#[test]
fn recognizes_only_the_exact_modern_api_socket_denial() {
    const DENIED: &str = "permission denied while trying to connect to the docker API at unix:///var/run/docker.sock\n";
    let mut result = TaskResult {
        // Docker version may print the first part of its format before returning the API error.
        stdout: "{\"Server.Version\":\n".into(),
        stderr: DENIED.into(),
        exit_code: 1,
        truncated: false,
    };
    assert!(socket_denied(&result));
    for exit_code in [0, 2, 137] {
        result.exit_code = exit_code;
        assert!(!socket_denied(&result));
    }
    result.exit_code = 1;
    result.truncated = true;
    assert!(!socket_denied(&result));
    result.truncated = false;
    for stderr in [
        DENIED.trim_end().to_owned(),
        DENIED.replace('\n', "\r\n"),
        format!(" {DENIED}"),
        format!("{DENIED}another error\n"),
        DENIED.replace("docker.sock", "docker.sock.other"),
        DENIED.replace("/var/run/", "/run/user/1000/"),
        DENIED.replace("unix:///var/run/docker.sock", "tcp://127.0.0.1:2375"),
        DENIED.replace("permission denied", "connection refused"),
    ] {
        result.stderr = stderr;
        assert!(!socket_denied(&result), "{:?}", result.stderr);
    }
    result.stderr.clear();
    result.stdout = DENIED.into();
    assert!(!socket_denied(&result));
}

#[test]
fn ordinary_success_timeout_or_daemon_errors_never_trigger_passwordless_sudo() {
    for (exit, stdout, stderr) in [
        (0, "{\"Version\":\"29.1.2\"}\n", ""),
        (
            0,
            "",
            "permission denied while trying to connect to the docker API at unix:///var/run/docker.sock\n",
        ),
        (124, "", "operation timed out\n"),
        (
            1,
            "",
            "Cannot connect to the Docker daemon at unix:///var/run/docker.sock. Is the docker daemon running?\n",
        ),
        (
            1,
            "",
            "permission denied while trying to connect to the docker API at unix:///run/user/1000/docker.sock\n",
        ),
        (
            1,
            "",
            "permission denied by the Docker authorization plugin\n",
        ),
    ] {
        assert!(!socket_denied(&TaskResult {
            exit_code: exit,
            stdout: stdout.into(),
            stderr: stderr.into(),
            truncated: false,
        }));
    }
}

#[cfg(target_os = "linux")]
#[test]
fn passwordless_reads_cannot_succeed_on_a_cached_timestamp_alone() {
    use std::process::Command;

    let command = query(Engine, "").unwrap().unwrap();
    let current = elevated(&command).unwrap();
    let old = current.replace("exec sudo -k -n --", "exec sudo -n --");
    let run = |command: &str, mode: &str| {
        // Replace the exact executable with a shell function before
        // execution. No sudo binary, Docker CLI, daemon or host is used.
        let command = command.replace("exec sudo ", "fixture_sudo ");
        assert!(!command.contains("exec sudo"));
        let sudo_model = r#"
mode=$1
fixture_sudo() {
    fresh=0
    if [ "$1" = -k ]; then fresh=1; shift; fi
    [ "$1" = -n ] && [ "$2" = -- ] && [ "$3" = docker ] &&
        [ "$4" = --host ] && [ "$5" = unix:///var/run/docker.sock ] &&
        [ "$6" = version ] && [ "$7" = --format ] && [ "$#" -eq 8 ] || return 91
    case "$mode:$fresh" in
        nopasswd:*|cached:0) printf '%s\n' '{"Version":"29.1.2"}'; return 0 ;;
        cached:1) printf '%s\n' 'sudo: a password is required' >&2; return 1 ;;
        *) return 92 ;;
    esac
}
"#;
        let output = Command::new("/bin/sh")
            .args(["-c", &format!("{sudo_model}\n{command}"), "fixture", mode])
            .env_clear()
            .output()
            .unwrap();
        TaskResult {
            exit_code: output.status.code().unwrap() as u32,
            stdout: String::from_utf8(output.stdout).unwrap(),
            stderr: String::from_utf8(output.stderr).unwrap(),
            truncated: false,
        }
    };

    let cached_with_old_flags = run(&old, "cached");
    assert_eq!(cached_with_old_flags.exit_code, 0);
    assert_eq!(cached_with_old_flags.stdout, "{\"Version\":\"29.1.2\"}\n");
    assert!(matches!(
        check_noninteractive(run(&current, "cached")),
        Err(RemoteError::DockerSudoPasswordRequired)
    ));
    let actual_nopasswd_model = check_noninteractive(run(&current, "nopasswd")).unwrap();
    assert_eq!(actual_nopasswd_model.stdout, "{\"Version\":\"29.1.2\"}\n");
}

#[test]
fn only_exact_noninteractive_password_diagnostic_is_actionable() {
    const NEEDS: &str = "sudo: a password is required\n";
    for (exit_code, stdout, stderr, truncated, actionable) in [
        (1, "", NEEDS, false, true),
        (0, "", NEEDS, false, false),
        (2, "", NEEDS, false, false),
        (1, "partial output", NEEDS, false, false),
        (1, "", NEEDS, true, false),
        (1, "", "sudo: a password is required", false, false),
        (
            1,
            "",
            "sudo: a password is required\nadditional output\n",
            false,
            false,
        ),
        (1, NEEDS, "", false, false),
        (
            1,
            "",
            "sudo: a terminal is required to read the password\n",
            false,
            false,
        ),
        (
            1,
            "",
            "This account is not allowed to run sudo.\n",
            false,
            false,
        ),
        (1, "", "sh: sudo: not found\n", false, false),
        (
            1,
            "",
            "Cannot connect to the Docker daemon at unix:///var/run/docker.sock.\n",
            false,
            false,
        ),
    ] {
        let result = check_noninteractive(TaskResult {
            stdout: stdout.into(),
            stderr: stderr.into(),
            exit_code,
            truncated,
        });
        assert_eq!(
            matches!(result, Err(RemoteError::DockerSudoPasswordRequired)),
            actionable
        );
    }
}
