//! Bounded read of local metadata for one immutable image, never a registry query.
use super::{PanelRow, image_id, reference, row};
use crate::{ssh::RemoteError, tasks::TaskResult};
use serde::Deserialize;
use serde_json::Value;
use std::collections::BTreeSet;

pub(super) const FORMAT: &str = concat!(
    r#"{"Id":{{json .Id}},"RepoTags":{{json .RepoTags}},"RepoDigests":{{json .RepoDigests}},"DeclaredPorts":"#,
    r#"{{if .Config}}[{{$sep := ""}}{{range $port, $_ := .Config.ExposedPorts}}{{print $sep}}{{json $port}}{{$sep = ","}}{{end}}]{{else}}null{{end}}}"#,
);
const MAX_REPLY: usize = 65_536;
const MAX_VALUES: usize = 64;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Snapshot {
    #[serde(rename = "Id")]
    id: String,
    #[serde(rename = "RepoTags", default)]
    tags: Value,
    #[serde(rename = "RepoDigests", default)]
    digests: Value,
    #[serde(rename = "DeclaredPorts", default)]
    ports: Value,
}

fn tag(text: &str) -> Option<String> {
    let tail = text.rsplit('/').next()?;
    (tail.contains(':') && !text.contains('@') && reference(text)).then(|| text.to_owned())
}

fn digest(text: &str) -> Option<String> {
    let (name, hash) = text.split_once('@')?;
    (!name.rsplit('/').next()?.contains(':') && image_id(hash) && reference(text))
        .then(|| text.to_owned())
}

fn port(text: &str) -> Option<String> {
    let (number, protocol) = text.split_once('/')?;
    let number_value = number.parse::<u16>().ok().filter(|&n| n > 0)?;
    if number_value.to_string() != number || !matches!(protocol, "tcp" | "udp" | "sctp") {
        return None;
    }
    Some(format!("{number} / {}", protocol.to_ascii_uppercase()))
}

fn values(input: Value, parse: fn(&str) -> Option<String>) -> Option<BTreeSet<String>> {
    let array = input.as_array()?;
    if array.len() > MAX_VALUES {
        return None;
    }
    let mut seen = BTreeSet::new();
    for entry in array {
        let value = parse(entry.as_str()?)?;
        if !seen.insert(value) {
            return None;
        }
    }
    Some(seen)
}

fn append(rows: &mut Vec<PanelRow>, key: &str, title: &str, items: Option<BTreeSet<String>>) {
    match items {
        None => rows.push(row(
            key,
            title,
            "Not reported in a supported format",
            "",
            "",
        )),
        Some(values) if values.is_empty() => rows.push(row(key, title, "None reported", "", "")),
        Some(values) => {
            for (index, value) in values.into_iter().enumerate() {
                rows.push(row(format!("{key}:{index}"), title, value, "", ""));
            }
        }
    }
}

pub(super) fn parse(target: &str, result: TaskResult) -> Result<Vec<PanelRow>, RemoteError> {
    let result = result.checked()?;
    if !image_id(target)
        || result.stdout.len() > MAX_REPLY
        || !result.stdout.trim_start().starts_with('{')
    {
        return Err(RemoteError::Failed);
    }
    let snapshot: Snapshot =
        serde_json::from_str(&result.stdout).map_err(|_| RemoteError::Failed)?;
    if snapshot.id != target {
        return Err(RemoteError::Failed);
    }

    let mut rows = Vec::new();
    append(&mut rows, "tag", "Local tag", values(snapshot.tags, tag));
    append(
        &mut rows,
        "digest",
        "Local repository digest record",
        values(snapshot.digests, digest),
    );
    append(
        &mut rows,
        "port",
        "Image-declared port",
        values(snapshot.ports, port),
    );
    Ok(rows)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::panels::docker::details::{DockerView::ImageMetadata, query};

    fn result(value: &str, exit_code: u32, truncated: bool) -> TaskResult {
        TaskResult {
            stdout: value.to_owned(),
            stderr: String::new(),
            exit_code,
            truncated,
        }
    }

    #[test]
    fn query_targets_one_local_image_and_projects_only_closed_fields_and_port_keys() {
        let id = format!("sha256:{}", "a".repeat(64));
        let command = query(ImageMetadata, &id, "").unwrap();
        assert!(
            command
                .contains("exec docker --host unix:///var/run/docker.sock image inspect --format")
        );
        assert!(command.ends_with(&format!(" -- '{}'", id)));
        for needed in [
            ".Id",
            ".RepoTags",
            ".RepoDigests",
            "range $port, $_ := .Config.ExposedPorts",
            "json $port",
        ] {
            assert!(command.contains(needed));
        }
        for forbidden in [
            "Config.Env",
            "Cmd",
            "History",
            "CreatedBy",
            "Auth",
            "docker pull",
            "manifest inspect",
        ] {
            assert!(!command.contains(forbidden));
        }
        assert!(query(ImageMetadata, "frontend:dev", "").is_none());
        assert!(query(ImageMetadata, &id, "other-scope").is_none());
    }

    #[test]
    fn exact_selected_metadata_stays_local_and_exposes_no_unknown_fields() {
        let id = format!("sha256:{}", "b".repeat(64));
        let named = format!("registry.example:5000/team/front@sha256:{}", "c".repeat(64));
        let output =
            serde_json::json!({"Id": id, "RepoTags": ["registry.example:5000/team/front:dev"],
            "RepoDigests": [named], "DeclaredPorts": ["80/tcp","443/sctp","53/udp"]})
            .to_string();
        let rows = parse(&id, result(&output, 0, false)).unwrap();
        assert_eq!(rows[0].subtitle, "registry.example:5000/team/front:dev");
        assert_eq!(rows[1].subtitle, named);
        assert!(rows.iter().any(|row| row.subtitle == "80 / TCP"));
        assert!(rows.iter().any(|row| row.subtitle == "443 / SCTP"));
        assert!(rows.iter().any(|row| row.subtitle == "53 / UDP"));
        assert!(rows.iter().all(|row| row.state.is_empty()));
        assert!(
            parse(
                &format!("sha256:{}", "f".repeat(64)),
                result(&output, 0, false)
            )
            .is_err()
        );
        assert!(parse(&id, result(&format!("{output}\n{output}"), 0, false)).is_err());
        assert!(
            parse(
                &id,
                result(&format!("{{\"Id\":\"wrong\",{}", &output[1..]), 0, false)
            )
            .is_err()
        );
        assert!(
            parse(
                &id,
                result(
                    &format!("{{\"Config\":\"unexpected\",{}", &output[1..]),
                    0,
                    false
                )
            )
            .is_err()
        );
        assert!(parse(&id, result(&output, 1, false)).is_err());
        assert!(parse(&id, result(&output, 0, true)).is_err());
    }

    #[test]
    fn invalid_absent_duplicate_and_oversized_fields_do_not_become_guessed_facts() {
        let id = format!("sha256:{}", "c".repeat(64));
        for fake in [
            "0/tcp",
            "080/tcp",
            "+80/tcp",
            "65536/udp",
            "80",
            "80/http",
            "80/tcp/udp",
            " 80/tcp",
        ] {
            let output =
                serde_json::json!({"Id":id, "RepoTags":["example/front:ok"], "RepoDigests":null,
                "DeclaredPorts": ["53/udp", fake]})
                .to_string();
            let rows = parse(&id, result(&output, 0, false)).unwrap();
            assert_eq!(rows.len(), 3);
            assert_eq!(rows[0].subtitle, "example/front:ok");
            assert_eq!(rows[1].subtitle, "Not reported in a supported format");
            assert_eq!(rows[2].subtitle, "Not reported in a supported format");
        }
        let many: Vec<_> = (1..=65).map(|n| format!("{n}/tcp")).collect();
        let output =
            serde_json::json!({"Id":id, "RepoTags":["with credentials@other"], "RepoDigests":[],
            "DeclaredPorts": many })
            .to_string();
        let rows = parse(&id, result(&output, 0, false)).unwrap();
        assert_eq!(rows[0].subtitle, "Not reported in a supported format");
        assert_eq!(rows[1].subtitle, "None reported");
        assert_eq!(rows[2].subtitle, "Not reported in a supported format");
        let missing =
            serde_json::json!({"Id":id, "RepoTags": ["example/front:ok","example/front:ok"]})
                .to_string();
        let rows = parse(&id, result(&missing, 0, false)).unwrap();
        assert!(
            rows.iter()
                .all(|r| r.subtitle == "Not reported in a supported format")
        );
        assert!(
            parse(
                &id,
                result(&format!("{missing}{}", " ".repeat(MAX_REPLY)), 0, false)
            )
            .is_err()
        );
    }
}
