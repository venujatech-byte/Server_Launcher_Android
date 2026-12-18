//! Reviewed packaged xrdp service lifecycle; no package, boot, password or
//! configuration writes. Start/restart require a proved IPv4 localhost bind.
use crate::{ssh::Session, tasks::ReviewedTask};
use std::sync::Arc;

const CONTROL: &str = include_str!("xrdp_control.sh");

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum XrdpControl {
    Start,
    Restart,
    Stop,
}

fn command(action: XrdpControl) -> String {
    let verb = match action {
        XrdpControl::Start => "start",
        XrdpControl::Restart => "restart",
        XrdpControl::Stop => "stop",
    };
    format!("verb={verb}\n{CONTROL}")
}

#[uniffi::export]
impl Session {
    /// An explicit one-use review is required before any SSH mutation.
    pub fn prepare_xrdp_control(self: Arc<Self>, action: XrdpControl) -> Option<Arc<ReviewedTask>> {
        self.review(command(action), None)
    }
}

#[test]
fn only_the_three_closed_verbs_target_the_packaged_unit() {
    for (action, verb) in [
        (XrdpControl::Start, "start"),
        (XrdpControl::Restart, "restart"),
        (XrdpControl::Stop, "stop"),
    ] {
        let plan = command(action);
        assert!(plan.starts_with(&format!("verb={verb}\n")));
        assert!(plan.contains("loopback_config"));
        assert!(plan.contains("--job-mode=fail \"$verb\" -- xrdp.service"));
        assert_eq!(plan.matches("/usr/bin/sudo -n").count(), 1);
        assert!(!plan.contains("apt-get") && !plan.contains("enable --"));
    }
}
