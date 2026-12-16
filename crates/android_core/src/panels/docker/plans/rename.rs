//! Rename only the exact container and visible name/state the user reviewed.
use super::*;

fn rename(id: &str, previous: &str, expected_state: &str, next: &str) -> Option<String> {
    if !full_id(id)
        || !resource(previous)
        || !resource(next)
        || previous == next
        || !matches!(expected_state, "created" | "exited" | "running" | "paused")
    {
        return None;
    }
    let expected = literal(&format!("{id} /{previous} {expected_state}"));
    let next = literal(next);
    // Do not fetch labels, mounts, environment variables or other invisible detail.
    Some(format!(
        "actual=$({ENGINE} container inspect --format '{{{{.Id}}}} {{{{.Name}}}} {{{{.State.Status}}}}' -- {id}) || exit 1\n\
         if [ \"$actual\" != {expected} ]; then printf '%s\\n' 'Container name or state changed. Refresh and review again.' >&2; exit 1; fi\n\
         {ENGINE} container rename -- {id} {next}"
    ))
}

#[uniffi::export]
impl Session {
    pub fn prepare_docker_rename(
        self: Arc<Self>,
        id: String,
        previous: String,
        expected_state: String,
        next: String,
    ) -> Option<Arc<ReviewedTask>> {
        let command = rename(&id, &previous, &expected_state, &next)?;
        self.review_docker(command, None, COMMAND_TIMEOUT)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn requires_exact_container_name_and_status_without_flags() {
        let id = "a".repeat(64);
        for (target, old, state, new) in [
            (&id[..12], "app", "running", "api"),
            (&*id, "bad name", "running", "api"),
            (&*id, "old", "removing", "api"),
            (&*id, "app", "running", "app"),
            (&*id, "app", "running", "-api"),
            (&*id, "app", "running", "x\ny"),
            (&*id, "app", "running", "  api"),
            (&*id, "app", "running", "app/api"),
            (
                &*id,
                "app",
                "running",
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            ),
        ] {
            assert!(rename(target, old, state, new).is_none());
        }
        for state in ["created", "exited", "running", "paused"] {
            let command = rename(&id, "app", state, "app.v2").unwrap();
            assert!(command.ends_with(&format!("container rename -- {id} 'app.v2'")));
            assert!(!command.contains("Labels") && !command.contains("Env"));
        }
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn synthetic_engine_rechecks_the_same_identity_before_rename() {
        use std::{fs, os::unix::fs::PermissionsExt, process::Command};
        let id = "9".repeat(64);
        let command = rename(&id, "app", "running", "front-end").unwrap();
        let dir = tempfile::tempdir().unwrap();
        let stub = dir.path().join("docker");
        // A local fixture executable, not a real engine, daemon, SSH or network.
        fs::write(
            &stub,
            r#"#!/bin/sh
[ "$1" = "--host" ] && [ "$2" = "unix:///var/run/docker.sock" ] && [ -z "$DOCKER_HOST" ] || exit 31
[ "$3" = "container" ] || exit 32
case "$4" in
    inspect)
        [ "$#" = 8 ] && [ "$5" = "--format" ] && [ "$7" = "--" ] && [ "$8" = "$ID" ] || exit 33
        [ "$REFUSE" = "no" ] || exit 34
        printf '%s\n' "$RECORD"
        ;;
    rename)
        [ "$#" = 7 ] && [ "$5" = "--" ] && [ "$6" = "$ID" ] && [ "$7" = "front-end" ] || exit 35
        printf 'one verified rename\n' > "$MARKER"
        ;;
    *) exit 36 ;;
esac
"#,
        )
        .unwrap();
        fs::set_permissions(&stub, fs::Permissions::from_mode(0o700)).unwrap();
        let marker = dir.path().join("renamed");
        let run = |record: &str, refuse: &str| {
            Command::new("/bin/sh")
                .env_clear()
                .env("PATH", dir.path())
                .env("ID", &id)
                .env("RECORD", record)
                .env("REFUSE", refuse)
                .env("MARKER", &marker)
                .env("DOCKER_HOST", "tcp://fixture.invalid:2375")
                .args(["-c", &command])
                .output()
                .unwrap()
        };
        for record in [
            format!("{id} /old running"),
            format!("{id} /app paused"),
            format!("{} /app running", "8".repeat(64)),
            format!("{id} /app running\n{id} /app running"),
        ] {
            assert!(!run(&record, "no").status.success());
            assert!(!marker.exists());
        }
        assert!(!run(&format!("{id} /app running"), "yes").status.success());
        assert!(!marker.exists());
        let ok = run(&format!("{id} /app running"), "no");
        assert!(
            ok.status.success(),
            "{:?} {:?}",
            ok.status,
            String::from_utf8_lossy(&ok.stderr)
        );
        assert_eq!(fs::read_to_string(marker).unwrap(), "one verified rename\n");
    }
}
