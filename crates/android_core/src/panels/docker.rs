mod access;
mod build_inputs;
mod build_observation;
mod details;
mod disk_usage;
mod plans;
mod readiness;
pub(super) use access::read as read_access;
mod recipe;
mod timeline;

use super::{
    PanelRow,
    RemotePanel::{self, *},
    row,
};
use crate::{
    ssh::{
        RemoteError::{self, Failed},
        Session,
    },
    tasks::{COMMAND_TIMEOUT, IMAGE_TIMEOUT, ReviewedTask, literal},
};
use serde_json::Value;
use std::sync::Arc;

// Keep the selected SSH machine as the sole endpoint, following the desktop
// transport in shared/docker/transport/command.rs. Never inherit a TCP context.
const ENGINE: &str = concat!(
    "unset DOCKER_HOST DOCKER_CONTEXT DOCKER_TLS_VERIFY DOCKER_CERT_PATH ",
    "DOCKER_CONFIG DOCKER_TLS DOCKER_API_VERSION DOCKER_DEFAULT_PLATFORM ",
    "BUILDX_BUILDER BUILDKIT_HOST && exec docker --host unix:///var/run/docker.sock"
);

fn full_id(id: &str) -> bool {
    id.len() == 64
        && id
            .bytes()
            .all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
}

fn image_id(id: &str) -> bool {
    id.strip_prefix("sha256:").is_some_and(full_id)
}

// Only request fields that actually get displayed. In particular no command
// arguments, image build environment, labels or container credentials.
fn template(keys: &[&str]) -> String {
    let fields = keys
        .iter()
        .map(|field| {
            let key = field.rsplit('.').next().unwrap_or(field);
            format!("\"{key}\":{{{{json .{field}}}}}")
        })
        .collect::<Vec<_>>()
        .join(",");
    format!("'{{{fields}}}'")
}

pub(super) fn query(panel: RemotePanel, target: &str) -> Result<Option<String>, RemoteError> {
    match panel {
        ContainerLogs | ContainerStats | ContainerDetail if !full_id(target) => return Err(Failed),
        ImageHistory if !image_id(target) => return Err(Failed),
        ProcessDetail => return Ok(None),
        ContainerLogs | ContainerStats | ContainerDetail | ImageHistory => {}
        _ if !target.is_empty() => return Err(Failed),
        _ => {}
    }
    let suffix = match panel {
        Engine => format!(
            "version --format {}",
            template(&[
                "Server.Version",
                "Server.Os",
                "Server.Arch",
                "Server.APIVersion",
                "Server.GoVersion"
            ])
        ),
        Containers => format!(
            "container ls --all --no-trunc --format {}",
            template(&["ID", "Names", "Image", "State", "Status", "Ports"])
        ),
        Images => format!(
            "image ls --no-trunc --format {}",
            template(&["ID", "Repository", "Tag", "Size", "CreatedSince"])
        ),
        Networks => format!(
            "network ls --no-trunc --format {}",
            template(&["ID", "Name", "Driver", "Scope"])
        ),
        Volumes => format!("volume ls --format {}", template(&["Name", "Driver"])),
        Compose => "compose ls --all --format json".into(),
        DiskUsage => disk_usage::SUFFIX.into(),
        ContainerLogs => format!("container logs --timestamps --tail 300 -- {target}"),
        ContainerStats => format!(
            "container stats --no-trunc --no-stream --format {} -- {target}",
            template(&["CPUPerc", "MemUsage", "MemPerc", "NetIO", "BlockIO", "PIDs"])
        ),
        ContainerDetail => format!(
            "container inspect --format {} -- {target}",
            template(&[
                "Name",
                "Config.Image",
                "State.Status",
                "State.StartedAt",
                "State.FinishedAt",
                "State.Pid",
                "State.ExitCode",
                "RestartCount",
                "HostConfig.ReadonlyRootfs",
                "HostConfig.NetworkMode"
            ])
        ),
        // Do not request CreatedBy: legacy build command strings can contain secrets.
        ImageHistory => format!(
            "image history --no-trunc --format {} -- {target}",
            template(&["ID", "CreatedSince", "Size"])
        ),
        _ => return Ok(None),
    };
    Ok(Some(format!("{ENGINE} {suffix}")))
}

fn scalar(value: &Value) -> Result<String, RemoteError> {
    match value {
        Value::String(v) if v.len() <= 8192 && !v.contains(char::is_control) => Ok(v.clone()),
        Value::Bool(_) | Value::Number(_) => Ok(value.to_string()),
        _ => Err(Failed),
    }
}

fn record(panel: RemotePanel, data: &Value, index: usize) -> Result<PanelRow, RemoteError> {
    let field = |key: &str| scalar(&data[key]);
    Ok(match panel {
        Containers => {
            let id = field("ID")?;
            if !full_id(&id) {
                return Err(Failed);
            }
            let mut detail = field("Status")?;
            let ports = field("Ports")?;
            if !ports.is_empty() {
                detail.push_str(&format!("\n{ports}"));
            }
            row(
                id,
                field("Names")?,
                field("Image")?,
                detail,
                field("State")?,
            )
        }
        Images => {
            let id = field("ID")?;
            if !image_id(&id) {
                return Err(Failed);
            }
            row(
                id,
                format!("{}:{}", field("Repository")?, field("Tag")?),
                field("Size")?,
                field("CreatedSince")?,
                "",
            )
        }
        ImageHistory => row(
            index.to_string(),
            field("CreatedSince")?,
            field("Size")?,
            field("ID")?,
            "",
        ),
        Networks => {
            let id = field("ID")?;
            if !full_id(&id) {
                return Err(Failed);
            }
            row(id, field("Name")?, field("Driver")?, "", field("Scope")?)
        }
        Volumes => {
            let name = field("Name")?;
            row(&name, &name, field("Driver")?, "", "")
        }
        Compose => {
            let name = field("Name")?;
            row(
                &name,
                &name,
                "Compose",
                field("ConfigFiles")?,
                field("Status")?,
            )
        }
        DiskUsage => {
            let kind = field("Type")?;
            row(
                &kind,
                &kind,
                field("Size")?,
                format!(
                    "{} active / {} total",
                    field("Active")?,
                    field("TotalCount")?
                ),
                field("Reclaimable")?,
            )
        }
        _ => return Err(Failed),
    })
}

fn logs(out: &str, error: &str) -> Result<Vec<PanelRow>, RemoteError> {
    // The CLI requests a 300-line tail. Allow multiline records and client
    // diagnostics, but never inflate a stream of newlines into millions of rows.
    let count = out.lines().count() + error.lines().count();
    if count > 4096 {
        return Err(Failed);
    }
    let mut lines = Vec::with_capacity(count);
    for (stream, text) in [("stdout", out), ("stderr", error)] {
        for (n, line) in text.lines().enumerate() {
            let (time, body) = line
                .split_once(' ')
                .filter(|(token, _)| token.contains('T') && token.ends_with('Z'))
                .unwrap_or(("", line));
            lines.push(row(format!("{stream}:{n}"), body, time, "", stream));
        }
    }
    lines.sort_by(|a, b| a.subtitle.cmp(&b.subtitle));
    Ok(lines)
}

pub(super) fn parse(
    panel: RemotePanel,
    text: &str,
    stderr: &str,
) -> Result<Vec<PanelRow>, RemoteError> {
    if panel == ContainerLogs {
        return logs(text, stderr);
    }
    if panel == Compose {
        let values = serde_json::from_str::<Vec<Value>>(text).map_err(|_| Failed)?;
        return values
            .iter()
            .enumerate()
            .map(|(i, v)| record(panel, v, i))
            .collect();
    }
    let mut rows = Vec::new();
    for (n, line) in text.lines().filter(|s| !s.trim().is_empty()).enumerate() {
        let value = serde_json::from_str::<Value>(line).map_err(|_| Failed)?;
        if matches!(panel, Engine | ContainerStats | ContainerDetail) {
            if n != 0 {
                return Err(Failed);
            }
            let obj = value.as_object().ok_or(Failed)?;
            for (name, item) in obj {
                let label = match name.as_str() {
                    "CPUPerc" => "CPU",
                    "MemUsage" => "Memory",
                    "MemPerc" => "Memory used",
                    "NetIO" => "Network I/O",
                    "BlockIO" => "Block I/O",
                    "APIVersion" => "API version",
                    "GoVersion" => "Go version",
                    "Os" => "OS",
                    "Arch" => "Architecture",
                    "StartedAt" => "Started",
                    "FinishedAt" => "Finished",
                    "ExitCode" => "Exit code",
                    "RestartCount" => "Restarts",
                    "ReadonlyRootfs" => "Read-only root",
                    "NetworkMode" => "Network mode",
                    "Version" | "PIDs" | "Name" | "Image" | "Pid" | "Status" => name.as_str(),
                    _ => continue,
                };
                rows.push(row(name, label, scalar(item)?, "", ""));
            }
        } else {
            rows.push(record(panel, &value, n)?);
        }
    }
    if rows.is_empty() && matches!(panel, Engine | ContainerDetail | ContainerStats) {
        return Err(Failed);
    }
    Ok(rows)
}

#[derive(Clone, Copy, uniffi::Enum)]
pub enum DockerAction {
    Start,
    Stop,
    Restart,
    Pause,
    Unpause,
    Pull,
}

fn reference(input: &str) -> bool {
    if input.is_empty() || input.len() > 384 || input.contains("//") {
        return false;
    }
    let (name, digest) = match input.split_once('@') {
        Some((name, value)) => (name, Some(value)),
        None => (input, None),
    };
    if digest.is_some_and(|d| !image_id(d)) {
        return false;
    }
    let mut path = name.split('/').peekable();
    let mut first = true;
    while let Some(part) = path.next() {
        let repo = if let Some((repo, suffix)) = part.split_once(':') {
            if path.peek().is_none() {
                if suffix.is_empty()
                    || suffix.len() > 128
                    || suffix.starts_with(['-', '.'])
                    || !suffix
                        .bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b"_.-".contains(&b))
                {
                    return false;
                }
            } else if !first
                || !suffix.bytes().all(|b| b.is_ascii_digit())
                || !matches!(suffix.parse::<u16>(), Ok(1..))
            {
                return false;
            }
            repo
        } else {
            part
        };
        if !repo
            .as_bytes()
            .first()
            .is_some_and(u8::is_ascii_alphanumeric)
            || !repo
                .as_bytes()
                .last()
                .is_some_and(u8::is_ascii_alphanumeric)
            || !repo
                .bytes()
                .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b"_.-".contains(&b))
        {
            return false;
        }
        first = false;
    }
    true
}

fn lifecycle(action: DockerAction, target: &str) -> Option<String> {
    let verb = match action {
        DockerAction::Start => "container start",
        DockerAction::Stop => "container stop",
        DockerAction::Restart => "container restart",
        DockerAction::Pause => "container pause",
        DockerAction::Unpause => "container unpause",
        DockerAction::Pull => "image pull",
    };
    let valid = if matches!(action, DockerAction::Pull) {
        reference(target)
    } else {
        full_id(target)
    };
    valid.then(|| format!("{ENGINE} {verb} -- {}", literal(target)))
}

#[uniffi::export]
impl Session {
    pub fn prepare_docker(
        self: Arc<Self>,
        action: DockerAction,
        target: String,
    ) -> Option<Arc<ReviewedTask>> {
        let timeout = match action {
            DockerAction::Pull => IMAGE_TIMEOUT,
            _ => COMMAND_TIMEOUT,
        };
        self.review_docker(lifecycle(action, &target)?, None, timeout)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn all_targets_are_unambiguous_and_queries_do_not_leak_commands() {
        let id = "a".repeat(64);
        // Docker's Go template field has a different case than the JSON tag.
        assert!(
            query(Engine, "")
                .unwrap()
                .unwrap()
                .contains(".Server.APIVersion")
        );
        let query_text = query(Containers, "").unwrap().unwrap();
        assert!(query_text.contains("--host unix:///var/run/docker.sock"));
        assert!(query_text.contains("--no-trunc"));
        assert!(query_text.contains("\"ID\":{{json .ID}}"));
        assert!(!query_text.contains(".Command"));
        for bad in ["name", "12ab", "-a", &"G".repeat(64), "a;false"] {
            assert!(query(ContainerDetail, bad).is_err());
            assert!(lifecycle(DockerAction::Stop, bad).is_none());
        }
        assert!(query(Images, &id).is_err());
        assert!(query(ContainerStats, &id).unwrap().unwrap().ends_with(&id));
        assert!(
            lifecycle(DockerAction::Restart, &id)
                .unwrap()
                .contains("container restart -- ")
        );
        for valid in [
            "nginx",
            "foo/api:rc-A",
            "registry.example:5000/ns/app:1.2",
            &format!("alpine@sha256:{id}"),
        ] {
            assert!(reference(valid), "{valid}");
        }
        for invalid in [
            "--config",
            "x;ls",
            "user:password@repo",
            "https://server/image",
            "a/../b",
            "repos:x/abc",
            "a:tag:double",
            "A/B",
            "a@sha256:00",
        ] {
            assert!(!reference(invalid), "{invalid}");
        }
    }

    #[test]
    fn parses_only_complete_rows_and_keeps_both_log_streams() {
        let id = "1".repeat(64);
        let line = serde_json::json!({"ID":id, "Names":"demo", "Image":"nginx", "State":"running", "Status":"Up 1m", "Ports":"127.0.0.1:8080->80/tcp"}).to_string();
        let rows = parse(Containers, &line, "").unwrap();
        assert_eq!(rows[0].id, id);
        assert!(rows[0].detail.contains("8080"));
        assert!(parse(Containers, &format!("{line}\n{{}}"), "").is_err());
        let usage = parse(DiskUsage, r#"{"Type":"Images","Size":"1.5GB","TotalCount":4,"Active":"3","Reclaimable":"0B (0%)"}"#, "").unwrap();
        assert_eq!(usage[0].state, "0B (0%)");
        assert!(parse(Compose, "[]", "").unwrap().is_empty());
        let logs = logs("2026-12-14T05:00:01Z hello", "2026-12-14T05:00:00Z warning").unwrap();
        assert!(parse(ContainerLogs, &"\n".repeat(4096), "warning").is_err());
        assert_eq!(logs[0].state, "stderr");
        assert_eq!(logs[1].title, "hello");
    }
}
