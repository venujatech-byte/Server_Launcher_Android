//! One bounded read of a saved project's current user-systemd invocation.
//! No startup, reload, subscriptions, privilege escalation, or raw shell input.
use super::project_identity;
use crate::{
    ssh::{RemoteError, Session},
    store::{self, SavedServer},
    tasks::literal,
};
use std::{fmt::Write as _, sync::Arc, time::Duration};

const PROBE: &str = include_str!("project_cpu_probe.sh");

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ProjectCpuSample {
    pub project_id: String,
    pub manager_owner: String,
    pub invocation_id: String,
    /// Wall elapsed time on the same Linux host, including brief suspension.
    pub host_cs: u64,
    /// Cumulative CPU time across the service cgroup, not a utilization reading.
    pub cpu_ns: u64,
}

fn plan(server: &SavedServer, key: &str) -> Option<String> {
    let (unit, _) = project_identity(server, key)?;
    let path = format!("/org/freedesktop/systemd1/unit/server_2dlauncher_2d{key}_2eservice");
    let identity =
        format!("s \"{unit}\"\ns \"Server Launcher {key}\"\nb true\ns \"loaded\"\ns \"active\"");
    Some(format!(
        "exec /usr/bin/timeout 2.5s /bin/sh -c {} project-cpu {} {} {}",
        literal(PROBE),
        literal(&unit),
        literal(&path),
        literal(&identity),
    ))
}

fn decimal(value: &str) -> Option<u64> {
    if value.is_empty()
        || value.len() > 20
        || !value.bytes().all(|b| b.is_ascii_digit())
        || (value.len() > 1 && value.starts_with('0'))
    {
        return None;
    }
    value.parse().ok()
}

fn manager(value: &str) -> Option<&str> {
    let (a, b) = value.strip_prefix(':')?.split_once('.')?;
    decimal(a)?;
    decimal(b)?;
    Some(value)
}

fn ticks(value: &str) -> Option<u64> {
    let (seconds, fraction) = value.split_once('.')?;
    if fraction.len() != 2 || !fraction.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    decimal(seconds)?
        .checked_mul(100)?
        .checked_add(fraction.parse().ok()?)
}

fn invocation(value: &str) -> Option<String> {
    let mut bytes = [0_u8; 16];
    let mut fields = value.strip_prefix("ay 16 ")?.split(' ');
    for b in &mut bytes {
        *b = u8::try_from(decimal(fields.next()?)?).ok()?;
    }
    if fields.next().is_some() || bytes == [0; 16] {
        return None;
    }
    let mut id = String::with_capacity(32);
    for b in bytes {
        write!(id, "{b:02x}").ok()?;
    }
    Some(id)
}

fn result(key: &str, stdout: &str) -> Option<ProjectCpuSample> {
    if stdout.len() > 512 || !stdout.is_ascii() {
        return None;
    }
    let mut lines = stdout.strip_suffix('\n')?.split('\n');
    let manager_owner = manager(lines.next()?)?.to_owned();
    let invocation_id = invocation(lines.next()?)?;
    let before = ticks(lines.next()?)?;
    let cpu_ns = decimal(lines.next()?.strip_prefix("t ")?)?;
    let after = ticks(lines.next()?)?;
    let bracket = after.checked_sub(before)?;
    // Avoid reporting a CPU/time point misaligned by a slow manager or command.
    if lines.next().is_some() || cpu_ns == u64::MAX || bracket > 25 {
        return None;
    }
    Some(ProjectCpuSample {
        project_id: key.to_owned(),
        manager_owner,
        invocation_id,
        host_cs: before.checked_add(bracket / 2)?,
        cpu_ns,
    })
}

#[uniffi::export]
impl Session {
    /// Separate opt-in project sampling path, never a generic systemd reader.
    pub async fn saved_project_cpu_sample(
        self: Arc<Self>,
        server: SavedServer,
        expected_key: String,
    ) -> Result<ProjectCpuSample, RemoteError> {
        let epoch = store::project_epoch();
        let owns = || {
            self.connected()
                && epoch == store::project_epoch()
                && store::saved_project(&self.workspace, &server).as_deref()
                    == Some(expected_key.as_str())
                && epoch == store::project_epoch()
        };
        if !owns() {
            return Err(RemoteError::Failed);
        }
        let command = plan(&server, &expected_key).ok_or(RemoteError::Failed)?;
        let out = self
            .clone()
            .read_streams_with_deadline(command, Duration::from_secs(4), RemoteError::Offline)
            .await?
            .checked()?;
        if !owns() || !out.stderr.is_empty() {
            return Err(RemoteError::Failed);
        }
        result(&expected_key, &out.stdout).ok_or(RemoteError::Failed)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const KEY: &str = "b7aba423fe1e0bec850ac989c34968e1";
    const INVOCATION: &str = "ay 16 0 10 255 1 2 3 4 5 6 7 8 9 10 11 12 13";

    fn sample(owner: &str, run: &str, before: &str, cpu: &str, after: &str) -> String {
        format!("{owner}\n{run}\n{before}\n{cpu}\n{after}\n")
    }

    #[test]
    fn uses_measured_host_midpoint_and_keeps_a_real_idle_counter() {
        let sample = result(KEY, &sample(":1.9", INVOCATION, "421.04", "t 0", "421.24")).unwrap();
        assert_eq!(sample.project_id, KEY);
        assert_eq!(sample.manager_owner, ":1.9");
        assert_eq!(sample.host_cs, 42114);
        assert_eq!(sample.cpu_ns, 0);
        assert_eq!(sample.invocation_id, "000aff0102030405060708090a0b0c0d");
        assert!(
            result(
                KEY,
                &self::sample(":1.9", INVOCATION, "421.04", "t 19", "421.04")
            )
            .is_some()
        );
    }

    #[test]
    fn rejects_unknown_sentinel_malformed_owner_and_wrong_timing() {
        for (owner, id, start, cpu, finish) in [
            (":1.9", INVOCATION, "0.01", "t 18446744073709551615", "0.02"),
            (
                ":1.9",
                "ay 16 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0",
                "0.01",
                "t 9",
                "0.02",
            ),
            (
                ":1.9",
                "ay 15 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5",
                "0.01",
                "t 9",
                "0.02",
            ),
            (":1.9", INVOCATION, "99.50", "t 9", "99.10"),
            (":1.9", INVOCATION, "99.10", "t 9", "99.36"),
            (":1.9", INVOCATION, "1.2", "t 9", "1.30"),
            (":1.9", INVOCATION, "1.22", "t -1", "1.30"),
            (
                "org.freedesktop.systemd1",
                INVOCATION,
                "0.01",
                "t 9",
                "0.02",
            ),
            (":1.9/extra", INVOCATION, "0.01", "t 9", "0.02"),
        ] {
            assert!(result(KEY, &sample(owner, id, start, cpu, finish)).is_none());
        }
        assert!(
            result(
                KEY,
                &(sample(":1.9", INVOCATION, "0.01", "t 9", "0.02") + "\n")
            )
            .is_none()
        );
    }

    #[test]
    fn exact_bounds_and_scope_exclude_service_mutations_and_unrelated_input() {
        let project = SavedServer {
            name: "Example".into(),
            cwd: "example".into(),
            port: 5173,
            command: "npm start".into(),
        };
        let command = plan(&project, KEY).unwrap();
        assert!(command.starts_with("exec /usr/bin/timeout 2.5s /bin/sh -c "));
        assert!(!command.contains("npm start"));
        for term in [
            "GetUnit",
            "GetNameOwner",
            "get-property",
            "InvocationID",
            "CPUUsageNSec",
            "/proc/uptime",
        ] {
            assert!(command.contains(term), "{term}");
        }
        for forbidden in [
            "LoadUnit",
            "StartUnit",
            "Subscribe",
            "GetAll",
            "systemctl",
            "sudo",
        ] {
            assert!(!command.contains(forbidden), "{forbidden}");
        }
        assert!(plan(&project, "not-a-saved-project-id").is_none());
    }
}
