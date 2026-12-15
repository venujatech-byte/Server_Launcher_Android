use crate::ssh::{RemoteError, Session};
use std::sync::Arc;

#[uniffi::export]
pub fn power_command(restart: bool) -> String {
    command(restart).into()
}

fn command(restart: bool) -> &'static str {
    if restart {
        "systemctl reboot"
    } else {
        "systemctl poweroff"
    }
}

#[uniffi::export]
impl Session {
    pub async fn power(self: Arc<Self>, restart: bool) -> Result<(), RemoteError> {
        self.exec(command(restart)).await.map(|_| ())
    }
}

#[test]
fn review_equals_command() {
    assert_eq!(power_command(true), "systemctl reboot");
    assert_eq!(power_command(false), "systemctl poweroff");
}
