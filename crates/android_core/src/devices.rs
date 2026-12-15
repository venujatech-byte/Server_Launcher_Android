//! Explicit diagnostics on an already authorized device attached to the
//! selected SSH host. No pairing, forwarding, network connects or caller shell.
use crate::{
    ssh::Session,
    tasks::{ReviewedTask, literal},
};
use std::sync::Arc;

#[derive(Clone, Copy, uniffi::Enum)]
pub enum DeviceAction {
    Devices,
    Model,
    OsRelease,
    Storage,
    Battery,
}

fn plan(serial: &str, action: DeviceAction) -> Option<String> {
    // Do not inherit an ADB server outside the selected host.
    let local = "unset ADB_SERVER_SOCKET ANDROID_ADB_SERVER_ADDRESS ANDROID_ADB_SERVER_PORT ANDROID_SERIAL || exit 1";
    let command = match action {
        DeviceAction::Devices => {
            return serial
                .is_empty()
                .then(|| format!("{local}\nexec adb devices -l"));
        }
        DeviceAction::Model => "getprop ro.product.model",
        DeviceAction::OsRelease => "getprop ro.build.version.release",
        DeviceAction::Storage => "df -h /data",
        DeviceAction::Battery => "dumpsys battery",
    };
    if serial.len() > 128
        || !serial
            .as_bytes()
            .first()
            .is_some_and(u8::is_ascii_alphanumeric)
        || !serial
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || b"_:.-".contains(&c))
    {
        return None;
    }
    let serial = literal(serial);
    Some(format!(
        "{local}\nstate=$(adb -s {serial} get-state) || exit 1\ntest \"$state\" = device || exit 1\nexec adb -s {serial} shell {command}"
    ))
}

#[uniffi::export]
impl Session {
    pub fn prepare_device(
        self: Arc<Self>,
        serial: String,
        action: DeviceAction,
    ) -> Option<Arc<ReviewedTask>> {
        self.review(plan(&serial, action)?, None)
    }
}

#[test]
fn action_and_authorized_serial_are_both_explicit() {
    assert!(
        plan("", DeviceAction::Devices)
            .unwrap()
            .ends_with("adb devices -l")
    );
    assert!(plan("device", DeviceAction::Devices).is_none());
    for invalid in [
        "",
        "-s",
        "all devices",
        "$(date)",
        "a;anything",
        "a\nb",
        &"x".repeat(129),
    ] {
        assert!(plan(invalid, DeviceAction::Battery).is_none());
    }
    for action in [
        DeviceAction::Battery,
        DeviceAction::Model,
        DeviceAction::OsRelease,
        DeviceAction::Storage,
    ] {
        let cmd = plan("emulator-5554", action).unwrap();
        assert!(cmd.contains("test \"$state\" = device || exit 1"));
        assert_eq!(cmd.matches("adb -s 'emulator-5554'").count(), 2);
        assert!(!cmd.contains("adb connect"));
        assert!(!cmd.contains("adb pair"));
    }
}
