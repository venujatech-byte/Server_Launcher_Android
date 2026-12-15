use crate::panels::{MAX_ROWS, bounded_lines};
use crate::ssh::{RemoteError, Session};
use std::{collections::BTreeMap, sync::Arc};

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
    let mut rows = BTreeMap::new();
    for line in bounded_lines(text, MAX_ROWS)? {
        let mut cols = line.split_ascii_whitespace();
        let udp = match cols.next() {
            Some("tcp") => false,
            Some("udp") => true,
            _ => continue,
        };
        let Some((address, port)) = cols.nth(3).and_then(|local| local.rsplit_once(':')) else {
            continue;
        };
        let Ok(port) = port.parse::<u16>() else {
            continue;
        };
        if port == 0 || address.is_empty() || address.len() > 128 {
            continue;
        }
        let name = line
            .split_once("users:((\"")
            .and_then(|(_, r)| r.split_once('"'))
            .map(|(n, _)| n)
            .filter(|n| !n.is_empty() && n.len() < 128 && !n.contains(char::is_control));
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
        parse(&self.exec("ss -H -lntup").await?)
    }
}

#[test]
fn preserves_protocol_address_and_fallback() {
    let rows = parse(
        "tcp LISTEN 0 128 [::]:53 [::]:* users:((\"named\",pid=1,fd=4))
udp UNCONN 0 0 [::]:53 [::]:*
tcp LISTEN 0 128 127.0.0.1:53 0.0.0.0:*
tcp LISTEN 0 128 127.0.0.1:53 0.0.0.0:*
udp bad input
tcp LISTEN 0 128 *:99999 *:*",
    )
    .unwrap();
    assert!(parse(&"tcp LISTEN 0 128 *:53 *:*\n".repeat(MAX_ROWS + 1)).is_err());
    assert_eq!(rows.len(), 3);
    assert_eq!(rows[1].name, "named");
    assert_eq!(rows[1].address, "[::]");
    assert!(rows[2].udp);
    assert_eq!(rows[2].name, "DNS");
}
