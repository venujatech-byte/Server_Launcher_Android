//! Read-only positive systemd evidence, not a complete TigerVNC session inventory.
use crate::ssh::{RemoteError, Session};
use std::sync::Arc;

const QUERY: &str = r#"LC_ALL=C SYSTEMD_COLORS=0 SYSTEMD_URLIFY=0 /usr/bin/systemctl --system --no-pager --no-ask-password --plain --no-legend --full --type=service --all list-units 'tigervncserver@*.service' 'vncserver@*.service'"#;

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum VncSystemUnits {
    ActiveOrChanging,
    NoneReported,
    Unknown,
}

fn matched_instance(unit: &str) -> bool {
    let instance = unit
        .strip_prefix("tigervncserver@")
        .or_else(|| unit.strip_prefix("vncserver@"))
        .and_then(|rest| rest.strip_suffix(".service"));
    instance.is_some_and(|value| {
        !value.is_empty()
            && value.len() <= 200
            && value
                .bytes()
                .all(|byte| byte.is_ascii_alphanumeric() || b"_.:-\\x".contains(&byte))
    })
}

fn parse(stdout: &str) -> VncSystemUnits {
    use VncSystemUnits::*;
    if stdout.len() > 16 * 1024
        || (!stdout.is_empty() && !stdout.ends_with('\n'))
        || stdout
            .bytes()
            .any(|byte| byte < b' ' && !matches!(byte, b'\n' | b'\t'))
    {
        return Unknown;
    }
    let mut active = false;
    for line in stdout.lines().filter(|line| !line.trim().is_empty()) {
        let mut fields = line.split_ascii_whitespace();
        let (Some(unit), Some(load), Some(state), Some(substate)) =
            (fields.next(), fields.next(), fields.next(), fields.next())
        else {
            return Unknown;
        };
        if !matched_instance(unit)
            || !matches!(
                load,
                "stub" | "loaded" | "not-found" | "bad-setting" | "error" | "merged" | "masked"
            )
            || !substate
                .bytes()
                .all(|byte| byte.is_ascii_lowercase() || byte == b'-')
        {
            return Unknown;
        }
        match state {
            "active" | "reloading" | "refreshing" | "activating" | "deactivating"
            | "maintenance" => active = true,
            "inactive" | "failed" => {}
            _ => return Unknown,
        }
    }
    if active {
        ActiveOrChanging
    } else {
        NoneReported
    }
}

#[uniffi::export]
impl Session {
    pub async fn vnc_system_units(self: Arc<Self>) -> Result<VncSystemUnits, RemoteError> {
        let result = self.clone().read_streams(QUERY.into()).await?;
        if !self.connected() {
            return Err(RemoteError::Offline);
        }
        // A warning may report incomplete output. Never infer absence from it.
        Ok(if !result.truncated && result.stderr.is_empty() {
            parse(&result.stdout)
        } else {
            VncSystemUnits::Unknown
        })
    }
}

#[cfg(test)]
mod tests {
    use super::{VncSystemUnits::*, *};

    #[test]
    fn uses_only_a_fixed_unprivileged_system_manager_read() {
        assert!(QUERY.contains("/usr/bin/systemctl --system"));
        assert!(QUERY.ends_with("list-units 'tigervncserver@*.service' 'vncserver@*.service'"));
        for denied in [
            "sudo",
            " stop ",
            " disable ",
            " uninstall ",
            " remove ",
            " --user ",
        ] {
            assert!(!QUERY.contains(denied));
        }
    }

    #[test]
    fn positive_matches_are_independent_of_the_selected_viewer_display() {
        for state in [
            "active",
            "activating",
            "deactivating",
            "reloading",
            "refreshing",
            "maintenance",
        ] {
            let output = format!(
                "  tigervncserver@:1.service loaded inactive dead Ignored\n  vncserver@:73.service loaded {state} start Ignored\n"
            );
            assert_eq!(parse(&output), ActiveOrChanging);
        }
        for output in [
            "",
            "  tigervncserver@:1.service loaded inactive dead Ignored\n",
            "  vncserver@:42.service loaded failed failed Ignored\n",
        ] {
            assert_eq!(parse(output), NoneReported);
        }
    }

    #[test]
    fn malformed_unexpected_or_excess_output_is_not_a_negative_observation() {
        for output in [
            "tigervncserver@:1.service loaded inactive dead",
            "tigervncserver@:1.service loaded inactive\n",
            "tigervncserver@.service loaded inactive dead\n",
            "vncserver@custom.service loaded unexpected dead\n",
            "other-vncserver@:1.service loaded inactive dead\n",
            "tigervncserver@:1.service loaded inactive dead\r\n",
            "vncserver@:9.service loaded active running\nWarning: incomplete\n",
        ] {
            assert_eq!(parse(output), Unknown);
        }
        assert_eq!(parse(&" ".repeat(17 * 1024)), Unknown);
    }
}
