//! Read persistent startup links from the system manager's Disable dry-run.
use super::valid_unit;
use crate::{
    ssh::{RemoteError, Session},
    tasks::literal,
};
use serde::Deserialize;
use std::{collections::BTreeSet, fmt::Write, sync::Arc};

const BUS: &str = "/usr/bin/env -i PATH=/usr/bin:/bin LC_ALL=C SYSTEMD_COLORS=0 SYSTEMD_URLIFY=0 /usr/bin/busctl --address=unix:path=/run/dbus/system_bus_socket --no-pager --json=short --timeout=2 --auto-start=no --allow-interactive-authorization=no";
const SERVICE: &str = "org.freedesktop.systemd1";
const ROOT: &str = "/org/freedesktop/systemd1";
const PERSISTENT: &str = "/etc/systemd/system/";

fn command(unit: &str) -> Option<String> {
    if !valid_unit(unit)
        || !unit.as_bytes().first().is_some_and(u8::is_ascii_alphabetic)
        || unit.contains(['@', ':', '\\'])
    {
        return None;
    }
    let mut path = format!("{ROOT}/unit/");
    for byte in unit.bytes() {
        if byte.is_ascii_alphanumeric() {
            path.push(char::from(byte));
        } else {
            write!(path, "_{byte:02x}").ok()?;
        }
    }
    // Exact v252 compact busctl property output, with a non-escaped ASCII unit.
    let expected = literal(&format!(
        "{{\"type\":\"s\",\"data\":\"{unit}\"}}\n{{\"type\":\"s\",\"data\":\"loaded\"}}\n{{\"type\":\"b\",\"data\":false}}"
    ));
    // The manager's read-only method invokes its UNIT_FILE_DRY_RUN and returns
    // only INSTALL_CHANGE_UNLINK paths. False selects the persistent layer.
    Some(format!(
        "verify() {{\n\
             observed=$({BUS} get-property {SERVICE} {path} {SERVICE}.Unit Id LoadState Transient) || return 1\n\
             [ \"$observed\" = {expected} ]\n\
         }}\nverify && {BUS} call {SERVICE} {ROOT} {SERVICE}.Manager GetUnitFileLinks sb {} false && verify",
        literal(unit)
    ))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Reply<'a> {
    #[serde(rename = "type")]
    signature: &'a str,
    #[serde(borrow)]
    data: [Vec<&'a str>; 1],
}

fn component(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 255
        && !name.starts_with('.')
        && name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"._-@:".contains(&b))
}

fn unit_name(name: &str) -> bool {
    component(name)
        && name.rsplit_once('.').is_some_and(|(base, kind)| {
            !base.is_empty()
                && matches!(
                    kind,
                    "service"
                        | "target"
                        | "timer"
                        | "socket"
                        | "path"
                        | "mount"
                        | "automount"
                        | "swap"
                        | "slice"
                        | "scope"
                        | "device"
                )
        })
}

fn display_path(path: &str) -> Option<&str> {
    let label = path.strip_prefix(PERSISTENT)?;
    let valid = if let Some((dir, file)) = label.split_once('/') {
        component(dir)
            && [".wants", ".requires", ".upholds"]
                .iter()
                .any(|suffix| dir.strip_suffix(suffix).is_some_and(unit_name))
            && unit_name(file)
    } else {
        unit_name(label)
    };
    valid.then_some(label)
}

fn parse(raw: &str) -> Result<Vec<String>, RemoteError> {
    if raw.len() > 8192 || !raw.ends_with('\n') {
        return Err(RemoteError::Failed);
    }
    let Reply {
        signature,
        data: [paths],
    } = serde_json::from_str(raw).map_err(|_| RemoteError::Failed)?;
    if signature != "as" || paths.len() > 24 {
        return Err(RemoteError::Failed);
    }
    let mut names = BTreeSet::new();
    for path in paths {
        if !names.insert(display_path(path).ok_or(RemoteError::Failed)?) {
            return Err(RemoteError::Failed);
        }
    }
    Ok(names.into_iter().map(str::to_owned).collect())
}

#[uniffi::export]
impl Session {
    pub async fn unit_startup_links(
        self: Arc<Self>,
        unit: String,
    ) -> Result<Vec<String>, RemoteError> {
        let result = self
            .clone()
            .read_streams(command(&unit).ok_or(RemoteError::Failed)?)
            .await?;
        if !self.connected() {
            return Err(RemoteError::Offline);
        }
        if !result.stderr.is_empty() {
            return Err(RemoteError::Failed);
        }
        parse(&result.stdout)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn persistent_paths_are_shown_without_absolute_roots_and_only_when_complete() {
        let sample = "{\"type\":\"as\",\"data\":[[\"/etc/systemd/system/multi-user.target.wants/web.service\",\"/etc/systemd/system/web.socket\",\"/etc/systemd/system/boot.target.upholds/helper.service\"]]}\n";
        assert_eq!(
            parse(sample).unwrap(),
            [
                "boot.target.upholds/helper.service",
                "multi-user.target.wants/web.service",
                "web.socket"
            ]
        );
        assert!(
            parse("{\"type\":\"as\",\"data\":[[]]}\n")
                .unwrap()
                .is_empty()
        );
        for bad in [
            "{\"type\":\"s\",\"data\":[[]]}\n",
            "{\"type\":\"as\",\"data\":[]}\n",
            "{\"type\":\"as\",\"data\":[[],[]]}\n",
            "{\"type\":\"as\",\"type\":\"as\",\"data\":[[]]}\n",
            "{\"type\":\"as\",\"data\":[[]],\"other\":0}\n",
            "{\"type\":\"as\",\"data\":[[]]}",
            "{\"type\":\"as\",\"data\":[[\"/run/systemd/system/web.service\"]]}\n",
            "{\"type\":\"as\",\"data\":[[\"/etc/systemd/system/../web.service\"]]}\n",
            "{\"type\":\"as\",\"data\":[[\"/etc/systemd/system/a.target.wants/../b.service\"]]}\n",
            "{\"type\":\"as\",\"data\":[[\"/etc/systemd/system/a.d/b.service\"]]}\n",
            "{\"type\":\"as\",\"data\":[[\"/etc/systemd/system/b\\u202e.service\"]]}\n",
            "{\"type\":\"as\",\"data\":[[\"/etc/systemd/system/b.service\",\"/etc/systemd/system/b.service\"]]}\n",
        ] {
            assert!(parse(bad).is_err(), "{bad}");
        }
        let count = (0..25)
            .map(|i| format!("\"/etc/systemd/system/a{i}.service\""))
            .collect::<Vec<_>>()
            .join(",");
        assert!(parse(&format!("{{\"type\":\"as\",\"data\":[[{count}]]}}\n")).is_err());
    }

    #[cfg(unix)]
    #[test]
    fn exact_scope_is_required_before_and_after_the_only_manager_read() {
        use std::process::Command;
        for denied in [
            "worker@site.service",
            "web:bad.service",
            "-web.service",
            "1web.service",
            "web\n.service",
        ] {
            assert!(command(denied).is_none());
        }
        let cmd = command("nginx-web.service").unwrap();
        for forbidden in ["sudo", "DisableUnitFiles", "EnableUnitFiles", "--now"] {
            assert!(!cmd.contains(forbidden));
        }
        assert!(cmd.contains("/unit/nginx_2dweb_2eservice"));
        assert_eq!(
            cmd.matches("GetUnitFileLinks sb 'nginx-web.service' false")
                .count(),
            1
        );
        let inert = cmd.replace(BUS, "fake_bus");
        assert!(!inert.contains("/usr/bin/"));
        let fixture = r#"mode=$1
n=0
fake_bus() {
    case "$1" in
      get-property)
        name=nginx-web.service
        transient=false
        state=loaded
        [ "$mode" != alias ] || name=another.service
        [ "$mode" != transient ] || transient=true
        [ "$mode" != not_loaded ] || state=not-found
        if [ "$mode" = stale ] && [ "$n" -ne 0 ]; then name=other.service; fi
        printf '{"type":"s","data":"%s"}\n{"type":"s","data":"%s"}\n{"type":"b","data":%s}\n' "$name" "$state" "$transient"
        ;;
      call)
        n=1
        printf '%s\n' '{"type":"as","data":[[]]}'
        ;;
      *) exit 97 ;;
    esac
}
"#;
        for (mode, success, stdout) in [
            ("exact", true, true),
            ("alias", false, false),
            ("transient", false, false),
            ("not_loaded", false, false),
            ("stale", false, true),
        ] {
            let run = Command::new("/bin/sh")
                .env_clear()
                .args(["-c", &format!("{fixture}{inert}"), "fixture", mode])
                .output()
                .unwrap();
            assert_eq!(run.status.success(), success, "{mode}");
            assert_eq!(!run.stdout.is_empty(), stdout, "{mode}");
        }
    }
}
