//! Project exactly one identified Docker CLI stats snapshot, not a stream or name lookup.
use super::{PanelRow, full_id, row};
use crate::{ssh::RemoteError, tasks::TaskResult};
use serde::Deserialize;

pub(super) const FIELDS: &[&str] = &[
    "ID", "CPUPerc", "MemUsage", "MemPerc", "NetIO", "BlockIO", "PIDs",
];

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Snapshot {
    #[serde(rename = "ID")]
    id: String,
    #[serde(rename = "CPUPerc")]
    cpu: String,
    #[serde(rename = "MemUsage")]
    memory: String,
    #[serde(rename = "MemPerc")]
    memory_pct: String,
    #[serde(rename = "NetIO")]
    network: String,
    #[serde(rename = "BlockIO")]
    block: String,
    #[serde(rename = "PIDs")]
    pids: String,
}

pub(in crate::panels) fn parse(
    target: &str,
    result: TaskResult,
) -> Result<Vec<PanelRow>, RemoteError> {
    let result = result.checked()?;
    if !full_id(target)
        || result.stdout.len() > 4096
        || !result.stdout.trim_start().starts_with('{')
    {
        return Err(RemoteError::Failed);
    }
    let snapshot: Snapshot =
        serde_json::from_str(&result.stdout).map_err(|_| RemoteError::Failed)?;
    if snapshot.id != target {
        return Err(RemoteError::Failed);
    }
    // A non-streaming Docker response for a stopped/restarting container can
    // include its true ID but no counters. The CLI formats that as all zeros;
    // do not confuse it with an idle running container reporting 0% CPU.
    let empty = |value: &str, zero: &str| matches!(value, "" | "--" | "-- / --") || value == zero;
    if empty(&snapshot.cpu, "0.00%")
        && empty(&snapshot.memory, "0B / 0B")
        && empty(&snapshot.memory_pct, "0.00%")
        && empty(&snapshot.network, "0B / 0B")
        && empty(&snapshot.block, "0B / 0B")
        && empty(&snapshot.pids, "0")
    {
        return Err(RemoteError::Failed);
    }
    let fields = [
        ("CPUPerc", "CPU", snapshot.cpu),
        ("MemUsage", "Memory", snapshot.memory),
        ("MemPerc", "Memory used", snapshot.memory_pct),
        ("NetIO", "Network I/O", snapshot.network),
        ("BlockIO", "Block I/O", snapshot.block),
        ("PIDs", "PIDs", snapshot.pids),
    ];
    fields
        .into_iter()
        .map(|(id, label, value)| {
            if value.len() > 160 || value.contains(char::is_control) {
                return Err(RemoteError::Failed);
            }
            Ok(row(id, label, value, "", ""))
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::panels::RemotePanel::ContainerStats;

    fn reply(out: String, exit_code: u32, truncated: bool) -> TaskResult {
        TaskResult {
            stdout: out,
            stderr: String::new(),
            exit_code,
            truncated,
        }
    }

    fn metrics(target: &str) -> String {
        serde_json::json!({
            "ID": target, "CPUPerc": "250.50%", "MemUsage": "64MiB / 256MiB", "MemPerc": "25.00%",
            "NetIO": "539kB / 606kB", "BlockIO": "0B / 13.3kB", "PIDs": "2"
        })
        .to_string()
    }

    #[test]
    fn only_the_exact_stats_target_and_closed_projection_are_read() {
        let id = "a".repeat(64);
        let command = super::super::query(ContainerStats, &id).unwrap().unwrap();
        assert!(command.contains(
            "exec docker --host unix:///var/run/docker.sock container stats --no-trunc --no-stream"
        ));
        assert!(command.ends_with(&format!(" -- {id}")));
        for field in FIELDS {
            assert!(command.contains(&format!("\"{field}\":{{{{json .{field}}}}}")));
        }
        assert!(super::super::query(ContainerStats, &id[..12]).is_err());
        assert!(super::super::parse(ContainerStats, &metrics(&id), "").is_err());
        let actual = parse(&id, reply(metrics(&id), 0, false)).unwrap();
        assert_eq!(actual.len(), 6);
        assert_eq!(
            (&*actual[3].id, &*actual[3].subtitle),
            ("NetIO", "539kB / 606kB")
        );
        assert_eq!(
            (&*actual[4].id, &*actual[4].subtitle),
            ("BlockIO", "0B / 13.3kB")
        );
    }

    #[test]
    fn exact_id_without_stats_is_not_a_measured_idle_container() {
        let id = "a".repeat(64);
        let empty = serde_json::json!({
            "ID": id, "CPUPerc": "0.00%", "MemUsage": "0B / 0B", "MemPerc": "0.00%",
            "NetIO": "0B / 0B", "BlockIO": "0B / 0B", "PIDs": "0"
        });
        assert!(parse(&id, reply(empty.to_string(), 0, false)).is_err());
        let absent = serde_json::json!({
            "ID": id, "CPUPerc": "--", "MemUsage": "-- / --", "MemPerc": "--",
            "NetIO": "--", "BlockIO": "--", "PIDs": "--"
        });
        assert!(parse(&id, reply(absent.to_string(), 0, false)).is_err());

        let mut idle = empty.clone();
        idle["MemUsage"] = "0B / 256MiB".into();
        let rows = parse(&id, reply(idle.to_string(), 0, false)).unwrap();
        assert_eq!(rows[0].subtitle, "0.00%");
        assert_eq!(rows[1].subtitle, "0B / 256MiB");
        assert_eq!(rows[3].subtitle, "0B / 0B");
    }

    #[test]
    fn reject_stale_missing_duplicate_and_failed_results_before_showing_metrics() {
        let id = "b".repeat(64);
        let stats = metrics(&id);
        for invalid in [
            "".into(),
            "{}".into(),
            metrics(&"c".repeat(64)),
            metrics(&id[..12]),
            serde_json::json!([id, "0.00%", "0B / 0B", "0.00%", "0B / 0B", "0B / 0B", "0"])
                .to_string(),
            format!("{stats}\n{stats}"),
            format!("{{\"ID\":\"other\",{}", &stats[1..]),
            format!("{{\"OTHER\":\"unrequested\",{}", &stats[1..]),
            stats.replace("539kB", &"x".repeat(161)),
            stats.replace("539kB", "x\\ny"),
        ] {
            assert!(
                parse(&id, reply(invalid.clone(), 0, false)).is_err(),
                "{invalid}"
            );
        }
        assert!(parse(&id, reply(stats.clone(), 1, false)).is_err());
        assert!(parse(&id, reply(stats.clone(), 0, true)).is_err());
        // Missing values can be explicitly reported by a compatible Docker CLI; no invented zero.
        let missing = stats.replace("250.50%", "--").replace("0B / 13.3kB", "--");
        let rows = parse(&id, reply(missing, 0, false)).unwrap();
        assert_eq!(rows[0].subtitle, "--");
        assert_eq!(rows[4].subtitle, "--");
    }
}
