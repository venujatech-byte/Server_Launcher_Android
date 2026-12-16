use crate::panels::{MAX_ROWS, bounded_lines};
use crate::ssh::{RemoteError, Session};
use std::{collections::BTreeMap, sync::Arc};

// This lists the selected host's existing local sockets. It never connects to
// a listener, requests privilege, or retries after the selected tool fails.
const QUERY: &str = r#"LC_ALL=C
export LC_ALL
if command -v ss >/dev/null 2>&1; then
    printf 'ss\n' && exec ss -H -lntup
elif command -v netstat >/dev/null 2>&1; then
    printf 'netstat\n' && exec netstat -lntu
else
    printf '%s\n' 'Port inventory requires ss or netstat on this host.' >&2
    exit 127
fi"#;

#[derive(uniffi::Record)]
pub struct SocketRow {
    pub address: String,
    pub port: u16,
    pub udp: bool,
    pub name: String,
}

fn fallback(port: u16) -> String {
    match port {
        22 => "SSH",
        53 => "DNS",
        80 => "HTTP",
        443 => "HTTPS",
        3306 => "MySQL",
        5432 => "PostgreSQL",
        6379 => "Redis",
        8080 => "HTTP alternate",
        27017 => "MongoDB",
        _ => return format!("Port {port}"),
    }
    .into()
}

fn parse(text: &str) -> Result<Vec<SocketRow>, RemoteError> {
    // The fixed query prints its source first. Neither tool emits a partial
    // line in a complete response; don't treat a clipped listing as inventory.
    if !text.ends_with('\n') {
        return Err(RemoteError::Failed);
    }
    let mut lines = bounded_lines(text, MAX_ROWS + 1)?;
    let netstat = match lines.next() {
        Some("ss") => false,
        Some("netstat") => true,
        _ => return Err(RemoteError::Failed),
    };
    let mut rows = BTreeMap::new();
    for line in lines {
        let mut cols = line.split_ascii_whitespace();
        let udp = match (netstat, cols.next()) {
            (_, Some("tcp")) | (true, Some("tcp4" | "tcp6")) => false,
            (_, Some("udp")) | (true, Some("udp4" | "udp6")) => true,
            _ => continue,
        };
        // ss has a State column before the queue fields; netstat does not.
        let local = cols.nth(if netstat { 2 } else { 3 });
        let Some((address, port)) = local.and_then(|local| local.rsplit_once(':')) else {
            continue;
        };
        let Ok(port) = port.parse::<u16>() else {
            continue;
        };
        if port == 0 || address.is_empty() || address.len() > 128 {
            continue;
        }
        let name = if netstat {
            None
        } else {
            line.split_once("users:((\"")
                .and_then(|(_, r)| r.split_once('"'))
                .map(|(n, _)| n)
                .filter(|n| !n.is_empty() && n.len() < 128 && !n.contains(char::is_control))
        };
        rows.entry((port, udp, address))
            .or_insert_with(|| SocketRow {
                address: address.into(),
                port,
                udp,
                name: name.map(str::to_owned).unwrap_or_else(|| fallback(port)),
            });
    }
    Ok(rows.into_values().collect())
}

#[uniffi::export]
impl Session {
    pub async fn listeners(self: Arc<Self>) -> Result<Vec<SocketRow>, RemoteError> {
        parse(&self.exec(QUERY).await?)
    }
}

#[test]
fn preserves_protocol_address_and_fallback() {
    let rows = parse(
        "ss
tcp LISTEN 0 128 [::]:53 [::]:* users:((\"named\",pid=1,fd=4))
udp UNCONN 0 0 [::]:53 [::]:*
tcp LISTEN 0 128 127.0.0.1:53 0.0.0.0:*
tcp LISTEN 0 128 127.0.0.1:53 0.0.0.0:*
udp bad input
tcp LISTEN 0 128 *:99999 *:*
",
    )
    .unwrap();
    assert!(
        parse(&format!(
            "ss\n{}",
            "tcp LISTEN 0 128 *:53 *:*\n".repeat(MAX_ROWS + 1)
        ))
        .is_err()
    );
    assert_eq!(rows.len(), 3);
    assert_eq!(rows[1].name, "named");
    assert_eq!(rows[1].address, "[::]");
    assert!(rows[2].udp);
    assert_eq!(rows[2].name, "DNS");
}

#[test]
fn netstat_preserves_numeric_ipv4_and_ipv6_tcp_and_udp_with_duplicates() {
    let rows = parse(
        "netstat
Active Internet connections (only servers)
Proto Recv-Q Send-Q Local Address           Foreign Address         State
tcp4       0      0 127.0.0.1:22            0.0.0.0:*               LISTEN
tcp6       0      0 :::22                   :::*                    LISTEN
tcp6       0      0 :::22                   :::*                    LISTEN
udp4       0      0 0.0.0.0:53              0.0.0.0:*
udp6       0      0 ::1:53                  :::*
tcp        0      0 :::8080                 :::*                    LISTEN
udp        0      0 :::5353                 :::*
tcp        0      0 0.0.0.0:invalid         0.0.0.0:*               LISTEN
",
    )
    .unwrap();
    let fields: Vec<_> = rows
        .iter()
        .map(|r| (r.address.as_str(), r.port, r.udp))
        .collect();
    assert_eq!(
        fields,
        [
            ("127.0.0.1", 22, false),
            ("::", 22, false),
            ("0.0.0.0", 53, true),
            ("::1", 53, true),
            ("::", 5353, true),
            ("::", 8080, false),
        ]
    );
    assert_eq!(rows[0].name, "SSH"); // Port convention only, not a claimed owner.
}

#[test]
fn never_parses_a_truncated_or_failed_inventory_as_success() {
    use crate::tasks::TaskResult;

    let complete = "netstat\ntcp 0 0 127.0.0.1:22 *:* LISTEN\n";
    assert!(parse("ss\n").unwrap().is_empty());
    assert!(parse("netstat\n").unwrap().is_empty());
    assert!(parse(complete.trim_end()).is_err());
    assert!(parse(complete.trim_start_matches("netstat\n")).is_err());
    for (exit_code, stderr, truncated) in [
        (1, "permission denied", false),
        (126, "could not start utility", false),
        (0, "", true),
    ] {
        let reply = TaskResult {
            stdout: complete.into(),
            stderr: stderr.into(),
            exit_code,
            truncated,
        };
        assert!(reply.checked().is_err()); // Session::exec gates stdout before parse.
    }
}

#[test]
fn fallback_branch_means_tool_absence_not_an_ss_error() {
    let (installed, otherwise) = QUERY.split_once("elif command -v netstat").unwrap();
    assert!(installed.contains("if command -v ss"));
    assert!(installed.ends_with("    printf 'ss\\n' && exec ss -H -lntup\n"));
    assert!(otherwise.contains("exec netstat -lntu"));
    assert!(otherwise.contains("exit 127"));
    assert!(!installed.contains("||"));
}
