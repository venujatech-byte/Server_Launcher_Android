//! Read-only observations for the selected, pinned Linux workspace.
//! Executables, unit state and sockets are independent evidence, not proof
//! of package ownership, login, or safe eligibility for a privileged action.
use super::xfce::XfceSessionVisibility;
use crate::{
    listeners::SocketRow,
    ssh::{RemoteError, Session},
};
use std::{net::IpAddr, sync::Arc};

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum DesktopServiceKind {
    Xrdp,
    TigerVnc,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum DesktopUnitState {
    Unknown,
    Missing,
    Active,
    Inactive,
    Failed,
    Other,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum DesktopListenerState {
    Unknown,
    NotObserved,
    LoopbackObserved,
    NonLoopbackObserved,
    // Only an xrdp report can use this narrower evidence.
    ExactIpv4LoopbackObserved,
}

#[derive(Debug, PartialEq, Eq, uniffi::Record)]
pub struct DesktopServiceStatus {
    pub port: u16,
    pub server_executable: bool,
    pub session_tool_executable: bool,
    pub service: DesktopUnitState,
    pub session_service: DesktopUnitState,
    pub xfce: XfceSessionVisibility,
    pub listener: DesktopListenerState,
    /// Positive dpkg record only; false is not proof that no package is installed.
    pub vnc_dpkg_installed_record: bool,
}

const COMMON: &str = r#"LC_ALL=C
export LC_ALL
have() {
    if command -v "$1" >/dev/null 2>&1; then printf 1; else printf 0; fi
}
xfce() {
    entry=0
    launcher=0
    if [ -f /usr/share/xsessions/xfce.desktop ] && [ -r /usr/share/xsessions/xfce.desktop ]; then entry=1; fi
    if [ -f /usr/bin/xfce4-session ] && [ -x /usr/bin/xfce4-session ]; then launcher=1; fi
    printf '%s %s' "$entry" "$launcher"
}
"#;

const XRDP: &str = r#"unit() {
    states=$(systemctl --system --no-pager --no-ask-password show --property=LoadState --property=ActiveState -- "$1" 2>/dev/null) ||
        { printf unknown; return; }
    set -f
    load=
    active=
    for state in $states; do
        case "$state" in
            LoadState=*) [ -z "$load" ] || { printf unknown; return; }; load=${state#LoadState=} ;;
            ActiveState=*) [ -z "$active" ] || { printf unknown; return; }; active=${state#ActiveState=} ;;
            *) printf unknown; return ;;
        esac
    done
    case "$load:$active" in
        not-found:inactive) printf missing ;;
        loaded:active) printf active ;;
        loaded:inactive) printf inactive ;;
        loaded:failed) printf failed ;;
        loaded:activating|loaded:deactivating|loaded:reloading|loaded:maintenance|masked:inactive) printf other ;;
        *) printf unknown ;;
    esac
}
printf 'desktop-service/2 %s %s %s %s %s 0\n' "$(have xrdp)" "$(have xrdp-sesman)" "$(unit xrdp.service)" "$(unit xrdp-sesman.service)" "$(xfce)"
"#;

const VNC: &str = r#"server=0
helper=0
if command -v Xtigervnc >/dev/null 2>&1; then server=1; fi
if command -v tigervncserver >/dev/null 2>&1; then helper=1; fi
# Presence in PATH does not identify a package. Query one package without sudo
# or package changes. A missing tool/record, partial state, or query error stays
# unconfirmed; package presence does not establish who installed it.
record=0
if state=$(dpkg-query -W -f='${Package} ${db:Status-Eflag} ${db:Status-Status}\n' tigervnc-standalone-server 2>/dev/null) &&
    [ "$state" = 'tigervnc-standalone-server ok installed' ]; then record=1; fi
printf 'desktop-service/2 %s %s unknown unknown %s %s\n' "$server" "$helper" "$(xfce)" "$record"
"#;

fn command(protocol: DesktopServiceKind, port: u16) -> Option<String> {
    let query = match (protocol, port) {
        (DesktopServiceKind::Xrdp, 3389) => XRDP,
        (DesktopServiceKind::TigerVnc, 5900..=5999) => VNC,
        _ => return None,
    };
    Some(format!("{COMMON}{query}"))
}

fn unit(value: &str) -> Result<DesktopUnitState, RemoteError> {
    use DesktopUnitState::*;
    Ok(match value {
        "unknown" => Unknown,
        "missing" => Missing,
        "active" => Active,
        "inactive" => Inactive,
        "failed" => Failed,
        "other" => Other,
        _ => return Err(RemoteError::Failed),
    })
}

fn parse(value: &str, port: u16) -> Result<DesktopServiceStatus, RemoteError> {
    if value.len() > 128 {
        return Err(RemoteError::Failed);
    }
    let line = value.strip_suffix('\n').ok_or(RemoteError::Failed)?;
    let fields: Vec<_> = line.split(' ').collect();
    let [
        "desktop-service/2",
        server,
        tool,
        service,
        helper,
        entry,
        launcher,
        package,
    ] = fields.as_slice()
    else {
        return Err(RemoteError::Failed);
    };
    let flag = |field: &str| match field {
        "0" => Ok(false),
        "1" => Ok(true),
        _ => Err(RemoteError::Failed),
    };
    let vnc_dpkg_installed_record = flag(package)?;
    if vnc_dpkg_installed_record && !(5900..=5999).contains(&port) {
        return Err(RemoteError::Failed);
    }
    Ok(DesktopServiceStatus {
        port,
        server_executable: flag(server)?,
        session_tool_executable: flag(tool)?,
        service: unit(service)?,
        session_service: unit(helper)?,
        xfce: XfceSessionVisibility {
            entry_visible: flag(entry)?,
            launcher_executable: flag(launcher)?,
        },
        listener: DesktopListenerState::Unknown,
        vnc_dpkg_installed_record,
    })
}

fn listener(protocol: DesktopServiceKind, rows: &[SocketRow], port: u16) -> DesktopListenerState {
    use DesktopListenerState::*;
    let mut exact_ipv4_loopback = false;
    let mut other_loopback = false;
    let mut unrecognized = false;
    for row in rows.iter().filter(|row| !row.udp && row.port == port) {
        let address = row.address.trim_start_matches('[').trim_end_matches(']');
        let address = address.split_once('%').map_or(address, |(ip, _)| ip);
        match (address, address.parse::<IpAddr>()) {
            ("*", _) => return NonLoopbackObserved,
            (_, Ok(addr)) if addr.to_canonical().is_loopback() => {
                // Preserve the literal selected address; normalization also accepts mapped/other loopback.
                if row.address == "127.0.0.1" {
                    exact_ipv4_loopback = true;
                } else {
                    other_loopback = true;
                }
            }
            (_, Ok(_)) => return NonLoopbackObserved,
            _ => unrecognized = true,
        }
    }
    if unrecognized {
        Unknown
    } else if protocol == DesktopServiceKind::Xrdp && exact_ipv4_loopback && !other_loopback {
        ExactIpv4LoopbackObserved
    } else if exact_ipv4_loopback || other_loopback {
        LoopbackObserved
    } else {
        NotObserved
    }
}

#[uniffi::export]
impl Session {
    /// Requested explicitly by the native manager on the active SSH lease.
    pub async fn desktop_service_status(
        self: Arc<Self>,
        protocol: DesktopServiceKind,
        port: u16,
    ) -> Result<DesktopServiceStatus, RemoteError> {
        let query = command(protocol, port).ok_or(RemoteError::Failed)?;
        let mut report = parse(&self.clone().exec(query).await?, port)?;
        report.listener = match self.clone().listeners().await {
            Ok(rows) => listener(protocol, &rows, port),
            Err(RemoteError::Failed | RemoteError::Permission) => DesktopListenerState::Unknown,
            Err(error) => return Err(error),
        };
        if !self.connected() {
            return Err(RemoteError::Offline);
        }
        Ok(report)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn protocol_query_and_exact_status_never_claim_login_or_vnc_unit() {
        assert!(
            command(DesktopServiceKind::Xrdp, 3389)
                .unwrap()
                .contains("xrdp-sesman.service")
        );
        let vnc = command(DesktopServiceKind::TigerVnc, 5901).unwrap();
        assert!(!vnc.contains("systemctl"));
        for denied in ["sudo ", " curl ", "apt-get", " start ", " restart ", " rm "] {
            assert!(!vnc.contains(denied));
            assert!(
                !command(DesktopServiceKind::Xrdp, 3389)
                    .unwrap()
                    .contains(denied)
            );
        }
        assert!(command(DesktopServiceKind::Xrdp, 3390).is_none());
        assert!(command(DesktopServiceKind::TigerVnc, 6000).is_none());
        let active = parse("desktop-service/2 0 1 active missing 1 0 0\n", 3389).unwrap();
        assert_eq!(active.service, DesktopUnitState::Active);
        assert_eq!(active.session_service, DesktopUnitState::Missing);
        assert!(!active.server_executable && active.session_tool_executable);
        assert_eq!(active.listener, DesktopListenerState::Unknown);
        assert!(!active.vnc_dpkg_installed_record);
        assert!(
            parse("desktop-service/2 1 1 unknown unknown 1 0 1\n", 5901)
                .unwrap()
                .vnc_dpkg_installed_record
        );
        for malformed in [
            "desktop-service/2 1 0 active active 1 1 1\n", // not a VNC report
            "desktop-service/2 1 0 active active 1 1 2\n",
            "desktop-service/2 1 0 active active 1 1 0",
            "desktop-service/2 1 0 active active 1 1 0\n\n",
            "desktop-service/2 1 0 login-ok active 1 1 0\n",
            "desktop-service/2 １ 0 active active 1 1 0\n",
        ] {
            assert!(parse(malformed, 3389).is_err());
        }
    }

    #[cfg(unix)]
    #[test]
    fn vnc_package_observation_uses_an_exact_successful_read_only_query() {
        use std::{fs, os::unix::fs::PermissionsExt, process::Command};

        let fake = tempfile::tempdir().unwrap();
        let path = fake.path().join("dpkg-query");
        let inspect = |state: &str, code: &str| {
            let output = Command::new("/bin/sh")
                .args(["-c", &format!("xfce() {{ printf '0 0'; }}\n{VNC}")])
                .env_clear()
                .env("PATH", fake.path())
                .env("FAKE_STATE", state)
                .env("FAKE_CODE", code)
                .output()
                .unwrap();
            assert!(output.status.success());
            let parsed = parse(std::str::from_utf8(&output.stdout).unwrap(), 5901).unwrap();
            assert!(!parsed.server_executable && !parsed.session_tool_executable);
            parsed.vnc_dpkg_installed_record
        };
        assert!(!inspect("", "0")); // dpkg-query unavailable
        fs::write(
            &path,
            r#"#!/bin/sh
[ "$#" = 3 ] && [ "$1" = -W ] &&
[ "$2" = '-f=${Package} ${db:Status-Eflag} ${db:Status-Status}\n' ] &&
[ "$3" = tigervnc-standalone-server ] || exit 9
printf '%s\n' "$FAKE_STATE"
exit "$FAKE_CODE"
"#,
        )
        .unwrap();
        fs::set_permissions(path, fs::Permissions::from_mode(0o700)).unwrap();
        let installed = "tigervnc-standalone-server ok installed";
        assert!(inspect(installed, "0")); // No executable in PATH is needed.
        assert!(!inspect(installed, "1"));
        for state in [
            "",
            "tigervnc-tools ok installed",
            "tigervnc-standalone-server reinstreq installed",
            "tigervnc-standalone-server ok unpacked",
            "tigervnc-standalone-server ok config-files",
            "tigervnc-standalone-server ok installed\nother ok installed",
        ] {
            assert!(!inspect(state, "0"));
        }
    }

    #[test]
    fn observed_tcp_socket_scope_is_never_mistaken_for_ownership() {
        use DesktopListenerState::*;
        let row = |a: &str, port, udp| SocketRow {
            address: a.into(),
            port,
            udp,
            name: "not proof".into(),
        };
        let listener =
            |rows: &[SocketRow], port| super::listener(DesktopServiceKind::TigerVnc, rows, port);
        assert_eq!(listener(&[], 5901), NotObserved);
        assert_eq!(
            listener(&[row("127.0.0.1", 5901, false)], 5901),
            LoopbackObserved
        );
        assert_eq!(
            listener(&[row("*", 5901, true), row("*", 5902, false)], 5901),
            NotObserved
        );
        assert_eq!(
            listener(
                &[
                    row("[::1]", 5901, false),
                    row("[::ffff:127.0.0.1]", 5901, false)
                ],
                5901
            ),
            LoopbackObserved
        );
        assert_eq!(
            listener(
                &[row("127.0.0.1", 5901, false), row("*", 5901, false)],
                5901
            ),
            NonLoopbackObserved
        );
        assert_eq!(
            listener(&[row("192.0.2.10", 5901, false)], 5901),
            NonLoopbackObserved
        );
        assert_eq!(listener(&[row("unrecognized", 5901, false)], 5901), Unknown);
    }

    #[test]
    fn xrdp_exact_ipv4_requires_the_literal_selected_endpoint_and_no_other_listener() {
        use DesktopListenerState::*;
        let observe = |addresses: &[&str]| {
            let rows: Vec<_> = addresses
                .iter()
                .map(|address| SocketRow {
                    address: (*address).into(),
                    port: 3389,
                    udp: false,
                    name: "not owner evidence".into(),
                })
                .collect();
            listener(DesktopServiceKind::Xrdp, &rows, 3389)
        };
        assert_eq!(observe(&["127.0.0.1"]), ExactIpv4LoopbackObserved);
        assert_eq!(
            observe(&["127.0.0.1", "127.0.0.1"]),
            ExactIpv4LoopbackObserved
        );
        assert_eq!(observe(&[]), NotObserved);
        for other in ["[::1]", "::1", "[::ffff:127.0.0.1]", "127.0.0.2"] {
            assert_eq!(observe(&[other]), LoopbackObserved);
            assert_eq!(observe(&["127.0.0.1", other]), LoopbackObserved);
        }
        assert_eq!(observe(&["127.0.0.1", "*"]), NonLoopbackObserved);
        assert_eq!(observe(&["127.0.0.1", "192.0.2.2"]), NonLoopbackObserved);
        assert_eq!(observe(&["127.0.0.1", "unknown"]), Unknown);
    }
}
