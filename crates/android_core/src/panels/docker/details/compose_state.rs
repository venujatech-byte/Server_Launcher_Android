//! Observations of one project label, not a Compose file or deployment.
use super::{ENGINE, PanelRow, full_id, literal, plans, row, template};
use crate::{
    panels::bounded_lines,
    ssh::RemoteError::{self, Failed},
};
use serde::Deserialize;
use std::collections::HashSet;

const MAX_ROWS: usize = 256;
const MAX_BYTES: usize = 96 * 1024;
const COMPLETE: &str = "SL_COMPOSE_PROJECT_COMPLETE\n";

pub(super) fn query(project: &str) -> Option<String> {
    if !plans::resource(project) || project.bytes().any(|b| b.is_ascii_uppercase() || b == b'.') {
        return None;
    }
    let filter = literal(&format!("label=com.docker.compose.project={project}"));
    let format = template(&["ID", "Names", "State"]);
    let limit = MAX_ROWS + 1;
    let marker = COMPLETE.trim_end_matches('\n');
    // Label filtering precedes the limit in Moby. One overflow row is proof
    // the list is too large; do not show a truncated inventory as complete.
    // ENGINE execs Docker, so stamp success outside its subshell. Clear the
    // CLI's separate telemetry endpoint override; this read has one endpoint.
    Some(format!(
        "(unset DOCKER_CLI_OTEL_EXPORTER_OTLP_ENDPOINT && {ENGINE} \
         container ls --all --last {limit} --no-trunc --filter {filter} --format {format}) \
         && printf '%s\\n' '{marker}'"
    ))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields, rename_all = "PascalCase")]
struct Observation<'a> {
    #[serde(rename = "ID")]
    id: &'a str,
    names: &'a str,
    state: &'a str,
}

fn primary_name(names: &str) -> Option<&str> {
    if names.len() > 512 {
        return None;
    }
    let mut name = None;
    // Docker's non-truncated Names can include legacy link aliases. Do not
    // return the aliases, or guess if there is no unique unqualified name.
    for value in names.split(',') {
        if let Some((container, alias)) = value.split_once('/') {
            if !plans::resource(container) || !plans::resource(alias) {
                return None;
            }
        } else if !plans::resource(value) || name.replace(value).is_some() {
            return None;
        }
    }
    name
}

pub(super) fn parse(output: &str, stderr: &str) -> Result<Vec<PanelRow>, RemoteError> {
    if output.len() > MAX_BYTES || !stderr.is_empty() {
        return Err(Failed);
    }
    let body = output.strip_suffix(COMPLETE).ok_or(Failed)?;
    if !body.is_empty() && !body.ends_with('\n') {
        return Err(Failed);
    }
    let mut ids = HashSet::new();
    let mut names = HashSet::new();
    let mut rows = Vec::new();
    for line in bounded_lines(body, MAX_ROWS)? {
        let data: Observation<'_> = serde_json::from_str(line).map_err(|_| Failed)?;
        let name = primary_name(data.names).ok_or(Failed)?;
        if !full_id(data.id)
            || !matches!(
                data.state,
                "created" | "restarting" | "running" | "removing" | "paused" | "exited" | "dead"
            )
            || !ids.insert(data.id)
            || !names.insert(name)
        {
            return Err(Failed);
        }
        rows.push(row(data.id, name, "", "", data.state));
    }
    rows.sort_unstable_by(|a, b| a.title.cmp(&b.title));
    Ok(rows)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn line(id: usize, names: &str, state: &str) -> String {
        format!("{{\"ID\":\"{id:064x}\",\"Names\":\"{names}\",\"State\":\"{state}\"}}\n")
    }

    #[test]
    fn command_has_exact_label_endpoint_and_closed_projection() {
        let command = query("my_project-2").unwrap();
        assert!(command.contains("--host unix:///var/run/docker.sock"));
        assert!(command.contains("container ls --all --last 257 --no-trunc"));
        assert!(command.contains("--filter 'label=com.docker.compose.project=my_project-2'"));
        assert!(
            command.contains(
                r#"'{"ID":{{json .ID}},"Names":{{json .Names}},"State":{{json .State}}}'"#
            )
        );
        assert!(command.ends_with(") && printf '%s\\n' 'SL_COMPOSE_PROJECT_COMPLETE'"));
        for bad in [
            "",
            "Other",
            "-flag",
            "with.dot",
            "a,b",
            "a=b",
            "a\nb",
            "folder/name",
            &"a".repeat(129),
        ] {
            assert!(query(bad).is_none(), "{bad:?}");
        }
    }

    #[test]
    fn empty_only_after_complete_success_and_framing() {
        assert!(parse(COMPLETE, "").unwrap().is_empty());
        let good = line(1, "web", "running");
        for incomplete in [
            String::new(),
            good.clone(),
            format!("{}{COMPLETE}", good.trim_end()),
            format!("{COMPLETE}{good}"),
            format!("\n{COMPLETE}"),
        ] {
            assert!(parse(&incomplete, "").is_err());
        }
        assert!(parse(COMPLETE, "warning").is_err());
        assert!(parse(&format!("{}{COMPLETE}", " ".repeat(MAX_BYTES)), "").is_err());
    }

    #[test]
    fn complete_rows_keep_only_canonical_identity_and_observed_state() {
        let data = format!(
            "{}{}{COMPLETE}",
            line(1, "old/link,web", "running"),
            line(2, "db", "exited")
        );
        let rows = parse(&data, "").unwrap();
        assert_eq!(rows.len(), 2);
        assert_eq!(
            (rows[0].title.as_str(), rows[0].state.as_str()),
            ("db", "exited")
        );
        assert_eq!(
            (rows[1].title.as_str(), rows[1].state.as_str()),
            ("web", "running")
        );
        assert_eq!(rows[1].id, format!("{:064x}", 1));
        assert!(
            rows.iter()
                .all(|row| row.detail.is_empty() && row.subtitle.is_empty())
        );
        for invalid in [
            line(1, "web", "unknown"),
            line(1, "web,other", "running"),
            line(1, "other/link", "running"),
            line(1, "other/,web", "running"),
            good_with_extra_field(),
            line(1, "web", "running").replace(&format!("{:064x}", 1), "short"),
            line(1, "web", "running").replace("\"State\":", "\"State\":\"dead\",\"State\":"),
            format!("{}{}", line(1, "db", "running"), line(1, "web", "running")),
            format!("{}{}", line(1, "web", "running"), line(2, "web", "running")),
        ] {
            assert!(parse(&format!("{invalid}{COMPLETE}"), "").is_err());
        }
    }

    fn good_with_extra_field() -> String {
        line(1, "web", "running").replace("\"State\":", "\"Command\":\"not selected\",\"State\":")
    }

    #[test]
    fn overflow_sentinel_row_is_not_a_partial_inventory() {
        let body = (0..MAX_ROWS)
            .map(|id| line(id, &format!("web-{id}"), "paused"))
            .collect::<String>();
        assert_eq!(
            parse(&format!("{body}{COMPLETE}"), "").unwrap().len(),
            MAX_ROWS
        );
        let extra = line(MAX_ROWS, "overflow", "created");
        assert!(parse(&format!("{body}{extra}{COMPLETE}"), "").is_err());
    }
}
