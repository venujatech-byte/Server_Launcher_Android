//! One explicit read of the selected systemd manager, not a service or privilege test.
use super::{RemoteError, Session, systemctl};
use std::sync::Arc;

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum ManagerReadiness {
    CliMissing,
    Unavailable,
    Running,
    Degraded,
    OtherState,
}

fn command(user: bool) -> String {
    let ctl = systemctl(user);
    format!(
        r#"if ! command -v systemctl >/dev/null 2>&1; then
    printf '%s\n' cli-missing
    exit 0
fi
# Use the host's standard local manager buses, not an inherited address override.
unset DBUS_SYSTEM_BUS_ADDRESS DBUS_SESSION_BUS_ADDRESS DBUS_STARTER_ADDRESS DBUS_STARTER_BUS_TYPE
if LC_ALL=C SYSTEMD_COLORS=0 {ctl} show --property=SystemState --value 2>/dev/null; then
    printf '%s\n' manager-replied
else
    printf '%s\n' manager-unavailable
fi"#
    )
}

fn parse(output: &str) -> Result<ManagerReadiness, RemoteError> {
    use ManagerReadiness::*;
    Ok(match output {
        "cli-missing\n" => CliMissing,
        "manager-unavailable\n" => Unavailable,
        "running\nmanager-replied\n" => Running,
        "degraded\nmanager-replied\n" => Degraded,
        "initializing\nmanager-replied\n"
        | "starting\nmanager-replied\n"
        | "maintenance\nmanager-replied\n"
        | "stopping\nmanager-replied\n"
        | "offline\nmanager-replied\n"
        | "unknown\nmanager-replied\n" => OtherState,
        _ => return Err(RemoteError::Failed),
    })
}

#[uniffi::export]
impl Session {
    pub async fn systemd_readiness(
        self: Arc<Self>,
        user: bool,
    ) -> Result<ManagerReadiness, RemoteError> {
        parse(&self.exec(command(user)).await?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use ManagerReadiness::*;

    #[test]
    fn manager_states_do_not_turn_missing_or_malformed_data_into_success() {
        for (text, expected) in [
            ("cli-missing\n", CliMissing),
            ("manager-unavailable\n", Unavailable),
            ("running\nmanager-replied\n", Running),
            ("degraded\nmanager-replied\n", Degraded),
            ("starting\nmanager-replied\n", OtherState),
        ] {
            assert_eq!(parse(text).unwrap(), expected);
        }
        for bad in [
            "",
            "running",
            "running\nmanager-replied",
            "running\nmanager-unavailable\n",
            "running\n\nrunning\nmanager-replied\n",
            "not a systemd status\nmanager-replied\n",
        ] {
            assert!(parse(bad).is_err());
        }
    }

    #[test]
    fn check_is_one_read_on_the_exact_selected_scope() {
        for (user, scope) in [(true, "--user"), (false, "--system")] {
            let script = command(user);
            assert_eq!(
                script
                    .matches(" show --property=SystemState --value")
                    .count(),
                1
            );
            assert!(script.contains(&format!(
                "systemctl {scope} --no-pager --no-ask-password show "
            )));
            for prohibited in [
                "sudo",
                " restart ",
                " enable ",
                " --host",
                " --machine",
                "docker",
                " --wait",
            ] {
                assert!(!script.contains(prohibited));
            }
        }
    }
}
