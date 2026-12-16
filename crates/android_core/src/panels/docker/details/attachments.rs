//! One local Docker network snapshot; not a container state or removal check.
use super::{Failed, PanelRow, RemoteError, full_id, plans, row};
use serde::Deserialize;
use std::net::IpAddr;

const MAX_BYTES: usize = 96 * 1024;
const MAX_ATTACHMENTS: usize = 256;

// Preserve an explicitly reported empty map; incompatible/missing results never
// become []. Do not project attachment records for the wrong/nonlocal network.
const FORMAT: &str = concat!(
    r#"{"id":{{json .Id}},"scope":{{json .Scope}},"attachments":"#,
    r#"{{if or (ne .Id "@NETWORK@") (ne .Scope "local") (eq .Containers nil)"#,
    r#" (gt (len .Containers) 256)}}null{{else}}[{{$sep := ""}}"#,
    r#"{{range $id,$endpoint := .Containers}}{{$sep}}{"id":{{json $id}},"name":{{json $endpoint.Name}},"#,
    r#""ipv4":{{json $endpoint.IPv4Address}},"ipv6":{{json $endpoint.IPv6Address}}}{{$sep = ","}}"#,
    r#"{{end}}]{{end}}}"#,
);

pub(super) fn projection(id: &str) -> String {
    debug_assert!(full_id(id));
    FORMAT.replace("@NETWORK@", id)
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Snapshot<'a> {
    id: &'a str,
    scope: &'a str,
    #[serde(borrow)]
    attachments: Vec<Attachment<'a>>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Attachment<'a> {
    id: &'a str,
    name: &'a str,
    ipv4: &'a str,
    ipv6: &'a str,
}

fn address(value: &str, ipv6: bool) -> Result<Option<(IpAddr, u8)>, RemoteError> {
    if value.is_empty() {
        return Ok(None);
    }
    let (host, prefix) = value.split_once('/').ok_or(Failed)?;
    let ip = host.parse::<IpAddr>().map_err(|_| Failed)?;
    if ip.is_ipv6() != ipv6
        || ip.is_unspecified()
        || ip.is_multicast()
        || prefix.is_empty()
        || prefix.len() > 3
        || !prefix.bytes().all(|b| b.is_ascii_digit())
    {
        return Err(Failed);
    }
    let bits = prefix.parse::<u8>().map_err(|_| Failed)?;
    if bits > if ipv6 { 128 } else { 32 } {
        return Err(Failed);
    }
    Ok(Some((ip, bits)))
}

fn checked_row(item: Attachment<'_>) -> Result<PanelRow, RemoteError> {
    // "ep-…" denotes an endpoint without a known container identity.
    if !full_id(item.id) || (!item.name.is_empty() && !plans::resource(item.name)) {
        return Err(Failed);
    }
    let detail = match (address(item.ipv4, false)?, address(item.ipv6, true)?) {
        (Some((a, x)), Some((b, y))) => format!("{a}/{x}\n{b}/{y}"),
        (Some((ip, prefix)), None) | (None, Some((ip, prefix))) => format!("{ip}/{prefix}"),
        (None, None) => String::new(),
    };
    let title = if item.name.is_empty() {
        &item.id[..12]
    } else {
        item.name
    };
    Ok(row(item.id, title, "", detail, ""))
}

pub(super) fn parse(target: &str, output: &str) -> Result<Vec<PanelRow>, RemoteError> {
    if !full_id(target) || output.len() > MAX_BYTES {
        return Err(Failed);
    }
    let mut data: Snapshot<'_> = serde_json::from_str(output).map_err(|_| Failed)?;
    if data.id != target || data.scope != "local" || data.attachments.len() > MAX_ATTACHMENTS {
        return Err(Failed);
    }
    data.attachments.sort_unstable_by_key(|item| item.id);
    if data
        .attachments
        .windows(2)
        .any(|pair| pair[0].id == pair[1].id)
    {
        return Err(Failed);
    }
    data.attachments.into_iter().map(checked_row).collect()
}

#[cfg(test)]
mod tests {
    use super::super::{NetworkAttachments, query};
    use super::*;

    fn snapshot(id: &str, scope: &str, attachments: &str) -> String {
        format!(r#"{{"id":"{id}","scope":"{scope}","attachments":{attachments}}}"#)
    }

    fn item(id: &str, name: &str, ipv4: &str, ipv6: &str) -> String {
        format!(r#"{{"id":"{id}","name":"{name}","ipv4":"{ipv4}","ipv6":"{ipv6}"}}"#)
    }

    #[test]
    fn only_the_fixed_engine_and_exact_network_receive_the_closed_projection() {
        let id = "a".repeat(64);
        let command = query(NetworkAttachments, &id, "").unwrap();
        assert!(command.contains("--host unix:///var/run/docker.sock network inspect --format"));
        assert!(command.ends_with(&format!(" -- '{id}'")));
        assert!(command.contains(&format!(r#"(ne .Id "{id}")"#)));
        assert!(command.contains(r#"(ne .Scope "local") (eq .Containers nil)"#));
        assert!(command.contains(&format!("(gt (len .Containers) {MAX_ATTACHMENTS})")));
        for denied in [
            "{{json .Containers}}",
            ".Labels",
            ".Env",
            ".Options",
            ".IPAM",
            ".Gateway",
            " disconnect ",
            " connect ",
        ] {
            assert!(!command.contains(denied));
        }
        for bad in ["bridge", "0123456789ab", "-option", &"A".repeat(64)] {
            assert!(query(NetworkAttachments, bad, "").is_none());
        }
        assert!(query(NetworkAttachments, &id, "unrelated").is_none());
    }

    #[test]
    fn scoped_rows_are_sorted_by_full_container_id_without_inferred_state() {
        let id = "a".repeat(64);
        let first = "2".repeat(64);
        let last = "f".repeat(64);
        let a = item(&first, "cache.1", "192.0.2.2/24", "2001:0DB8:0:0::2/064");
        let b = item(&last, "", "", "");
        let rows = parse(&id, &snapshot(&id, "local", &format!("[{b},{a}]"))).unwrap();
        assert_eq!(rows.len(), 2);
        assert_eq!(
            (
                &rows[0].id[..],
                &rows[0].title[..],
                &rows[0].subtitle[..],
                &rows[0].detail[..],
                &rows[0].state[..]
            ),
            (
                &first[..],
                "cache.1",
                "",
                "192.0.2.2/24\n2001:db8::2/64",
                ""
            )
        );
        assert_eq!(rows[1].id, last);
        assert_eq!(rows[1].title, &last[..12]);
        assert!(rows[1].subtitle.is_empty() && rows[1].detail.is_empty());
    }

    #[test]
    fn only_complete_confirmed_empty_snapshots_count_as_empty() {
        let network = "a".repeat(64);
        let wrong = "f".repeat(64);
        assert!(
            parse(&network, &snapshot(&network, "local", "[]"))
                .unwrap()
                .is_empty()
        );
        for output in [
            snapshot(&wrong, "local", "[]"),
            snapshot(&network, "swarm", "[]"),
            snapshot(&network, "local", "null"),
            format!(r#"{{"id":"{network}","scope":"local"}}"#),
            format!(r#"{{"id":"{network}","id":"{network}","scope":"local","attachments":[]}}"#),
            format!(r#"{{"id":"{network}","scope":"local","attachments":[],"Options":"partial"}}"#),
            format!(r#"{{"id":"{network}","scope":"local","attachments":["#),
            format!(
                "{}\n{}",
                snapshot(&network, "local", "[]"),
                snapshot(&network, "local", "[]")
            ),
            format!(
                "{}{}",
                snapshot(&network, "local", "[]"),
                " ".repeat(MAX_BYTES)
            ),
        ] {
            assert!(parse(&network, &output).is_err());
        }
    }

    #[test]
    fn bad_or_excessive_attachments_fail_the_entire_snapshot() {
        let network = "a".repeat(64);
        let valid = item(&"b".repeat(64), "worker", "198.51.100.2/24", "");
        for item in [
            format!("{valid},{valid}"),
            item(&format!("ep-{}", "b".repeat(64)), "orphan", "", ""),
            item(&"c".repeat(64), "has space", "", ""),
            item(&"c".repeat(64), "worker", "0.0.0.0/0", ""),
            item(&"c".repeat(64), "worker", "", "::/0"),
            item(&"c".repeat(64), "worker", "::1/64", ""),
            item(&"c".repeat(64), "worker", "192.0.2.2/33", ""),
            item(&"c".repeat(64), "worker", "192.0.2.2", ""),
            item(&"c".repeat(64), "worker", "", "2001:db8::2/129"),
            format!(
                r#"{{"id":"{}","name":"worker","ipv4":"","ipv6":"","env":"redacted"}}"#,
                "d".repeat(64)
            ),
        ] {
            let output = snapshot(&network, "local", &format!("[{item}]"));
            assert!(parse(&network, &output).is_err());
        }
        let maximum = (0..MAX_ATTACHMENTS)
            .map(|i| item(&format!("{i:064x}"), "worker", "", ""))
            .collect::<Vec<_>>()
            .join(",");
        let full = snapshot(&network, "local", &format!("[{maximum}]"));
        assert_eq!(parse(&network, &full).unwrap().len(), MAX_ATTACHMENTS);
        let extra = item(&format!("{MAX_ATTACHMENTS:064x}"), "another", "", "");
        let output = snapshot(&network, "local", &format!("[{maximum},{extra}]"));
        assert!(output.len() < MAX_BYTES);
        assert!(parse(&network, &output).is_err());
    }
}
