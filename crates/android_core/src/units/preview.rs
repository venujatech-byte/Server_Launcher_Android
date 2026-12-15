//! One inert GET of a saved host project's root. No local listener, tunnel or browser.
use super::{SavedServer, literal, project_guard, project_identity, systemctl};

pub(super) fn command(server: &SavedServer, key: &str) -> Option<String> {
    let (unit, marker) = project_identity(server, key)?;
    if server.port < 1024 {
        return None;
    }
    let guard = project_guard(&unit, &marker);
    let ctl = systemctl(true);
    // Only the numeric port enters the HTTP command. -q must be curl's first option.
    // Older curl ignores max-filesize without Content-Length. Cap transport output at
    // 64 KiB + the ten-byte status trailer + one sentinel byte, preserving curl failures.
    let read = literal(&format!(
        r#"curl -q --proto =http --proxy "" --noproxy "*" --no-netrc --no-location --max-redirs 0 --connect-timeout 2 --max-time 8 --max-filesize 65536 --silent --show-error --fail-with-body --write-out "\nHTTP %{{response_code}}\n" -- http://127.0.0.1:{}/ | head -c 65547"#,
        server.port
    ));
    Some(format!(
        "{guard} && {ctl} is-active --quiet -- {unit} && exec /usr/bin/env -i PATH=/usr/bin:/bin LC_ALL=C bash --noprofile --norc -o pipefail -c {read}"
    ))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_an_active_managed_project_can_request_its_own_loopback_root() {
        let key = "e".repeat(32);
        let mut project = SavedServer {
            name: "name; not a command".into(),
            port: 8080,
            cwd: "a/private/path".into(),
            command: "npm start".into(),
        };
        let plan = command(&project, &key).unwrap();
        assert!(!plan.contains(&project.name));
        assert!(!plan.contains(&project.cwd));
        assert!(!plan.contains(&project.command));
        assert!(plan.contains("--property=Transient"));
        assert!(plan.contains(&format!(
            "--property=Description --value -- server-launcher-{key}.service"
        )));
        assert!(plan.contains(&format!(
            "is-active --quiet -- server-launcher-{key}.service && exec /usr/bin/env -i"
        )));
        assert!(plan.contains(
            r#"curl -q --proto =http --proxy "" --noproxy "*" --no-netrc --no-location"#
        ));
        assert!(plan.contains("--max-time 8 --max-filesize 65536"));
        assert!(plan.ends_with("-- http://127.0.0.1:8080/ | head -c 65547'"));
        assert!(command(&project, "not-an-id").is_none());
        project.port = 443;
        assert!(command(&project, &key).is_none());
        project.port = 8080;
        project.command = "not a supported project".into();
        assert!(command(&project, &key).is_none());
    }
}
