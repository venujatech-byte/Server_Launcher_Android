//! Passive facts for the existing Unix-socket endpoint, never an engine probe.
use super::*;

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum EngineReadiness {
    CliMissing,
    StandardWritable,
    StandardRestricted,
    RootlessVisible,
    NoSocketVisible,
}

// Deliberately do not invoke docker (systemd could activate its socket unit),
// read CLI contexts, or resolve a path from inherited Docker variables.
const INSPECT: &str = r#"if ! command -v docker >/dev/null 2>&1; then
    printf 'no-cli\n'
    exit
fi
if [ -S /var/run/docker.sock ] && [ -w /var/run/docker.sock ]; then
    printf 'system-writable\n'
    exit
fi
user_id=$(id -u) || exit 1
case "$user_id" in
    ''|0|*[!0-9]*) ;;
    *) if [ -S "/run/user/$user_id/docker.sock" ]; then printf 'rootless-visible\n'; exit; fi ;;
esac
if [ -S /var/run/docker.sock ]; then
    printf 'system-restricted\n'
else
    printf 'no-visible-socket\n'
fi"#;

fn status(result: &str) -> Result<EngineReadiness, RemoteError> {
    match result {
        "no-cli\n" => Ok(EngineReadiness::CliMissing),
        "system-writable\n" => Ok(EngineReadiness::StandardWritable),
        "system-restricted\n" => Ok(EngineReadiness::StandardRestricted),
        "rootless-visible\n" => Ok(EngineReadiness::RootlessVisible),
        "no-visible-socket\n" => Ok(EngineReadiness::NoSocketVisible),
        _ => Err(Failed),
    }
}

#[uniffi::export]
impl Session {
    pub async fn docker_readiness(self: Arc<Self>) -> Result<EngineReadiness, RemoteError> {
        status(&self.exec(INSPECT).await?)
    }
}

#[cfg(test)]
mod tests {
    use super::{EngineReadiness::*, *};

    #[test]
    fn require_one_complete_passive_result() {
        for (wire, expected) in [
            ("no-cli\n", CliMissing),
            ("system-writable\n", StandardWritable),
            ("system-restricted\n", StandardRestricted),
            ("rootless-visible\n", RootlessVisible),
            ("no-visible-socket\n", NoSocketVisible),
        ] {
            assert_eq!(status(wire).unwrap(), expected);
        }
        for wire in [
            "",
            "no-cli",
            "system-writable\nrootless-visible\n",
            "/private/path\n",
            "denied\n",
        ] {
            assert!(status(wire).is_err());
        }
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn never_runs_the_cli_or_connects_to_a_daemon() {
        use std::{fs, os::unix::fs::PermissionsExt, process::Command};
        let fake = tempfile::tempdir().unwrap();
        let source = INSPECT
            .replace("/var/run/docker.sock", "/dev/null/not-a-socket")
            .replace(
                "/run/user/$user_id/docker.sock",
                "/dev/null/not-a-rootless-socket",
            );
        let run = || {
            Command::new("/bin/sh")
                .env_clear()
                .env("PATH", fake.path())
                .args(["-c", &source])
                .output()
                .unwrap()
        };
        let first = run();
        assert!(first.status.success());
        assert_eq!(first.stdout, b"no-cli\n");
        for (name, script) in [
            (
                "docker",
                "#!/bin/sh\nprintf 'Unexpected Docker invocation\\n' >&2\nexit 71\n",
            ),
            ("id", "#!/bin/sh\nprintf '1001\\n'\n"),
        ] {
            let p = fake.path().join(name);
            fs::write(&p, script).unwrap();
            fs::set_permissions(&p, fs::Permissions::from_mode(0o700)).unwrap();
        }
        let second = run();
        assert!(second.status.success() && second.stderr.is_empty());
        assert_eq!(second.stdout, b"no-visible-socket\n");
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn reports_the_standard_path_even_without_running_the_cli() {
        use std::{fs, os::unix::fs::PermissionsExt, process::Command};
        let fake = tempfile::tempdir().unwrap();
        let path = fake.path().join("visible-marker");
        fs::write(&path, b"").unwrap();
        let path = literal(path.to_str().unwrap());
        // Simulate metadata only. The managed fixture never needs to open or
        // bind even a local Unix socket to verify this shell branch.
        let source = INSPECT
            .replace("-S /var/run/docker.sock", &format!("-f {path}"))
            .replace("/var/run/docker.sock", &path);
        let docker = fake.path().join("docker");
        fs::write(&docker, "#!/bin/sh\nexit 71\n").unwrap();
        fs::set_permissions(&docker, fs::Permissions::from_mode(0o700)).unwrap();
        let reply = Command::new("/bin/sh")
            .env_clear()
            .env("PATH", fake.path())
            .args(["-c", &source])
            .output()
            .unwrap();
        assert!(reply.status.success() && reply.stderr.is_empty());
        assert_eq!(reply.stdout, b"system-writable\n");
    }
}
