use crate::{ssh::Session, tasks::ReviewedTask};
use std::sync::Arc;

#[uniffi::export]
pub fn power_command(restart: bool) -> String {
    if restart {
        "systemctl --no-ask-password reboot"
    } else {
        "systemctl --no-ask-password poweroff"
    }
    .into()
}

#[uniffi::export]
impl Session {
    // The app must show this immutable, session-bound review before sending.
    // No immediate power(bool) entry point or user-supplied command text.
    pub fn prepare_power(self: Arc<Self>, restart: bool) -> Option<Arc<ReviewedTask>> {
        self.review(power_command(restart), None)
    }
}

#[test]
fn fixed_power_commands_never_request_credentials_or_force() {
    assert_eq!(power_command(true), "systemctl --no-ask-password reboot");
    assert_eq!(power_command(false), "systemctl --no-ask-password poweroff");
}
