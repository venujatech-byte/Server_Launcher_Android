//! Read the requirements or start one new, reviewed Debian TigerVNC display.
//! Neither path installs a package or supplies a password.
use crate::{
    ssh::{RemoteError, Session},
    tasks::ReviewedTask,
};
use std::sync::Arc;

const CHECKS: &str = include_str!("vnc_start_checks.sh");
const START: &str = include_str!("vnc_start.sh");

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum VncStartReadiness {
    Observed,
    Account,
    UnsupportedHost,
    PasswordMetadata,
    PackagedTools,
    MandatoryPolicy,
    DisplayAvailability,
    Unknown,
}

fn display_port(display: u8) -> Option<u16> {
    (1..=99)
        .contains(&display)
        .then(|| 5900 + u16::from(display))
}

fn check_command(display: u8) -> Option<String> {
    let port = display_port(display)?;
    // Never append the actual launch body, not even the wrapper's dry run.
    Some(format!(
        "display={display}\nport={port}\nread_only=1\n{CHECKS}"
    ))
}

fn parse_readiness(stdout: &str, port: u16) -> VncStartReadiness {
    use VncStartReadiness::*;
    if stdout.len() > 96 {
        return Unknown;
    }
    let Some((reported_port, state)) = stdout
        .strip_suffix('\n')
        .and_then(|line| line.strip_prefix("vnc-start-readiness/1 "))
        .and_then(|line| line.split_once(' '))
    else {
        return Unknown;
    };
    if reported_port != port.to_string() {
        return Unknown;
    }
    match state {
        "observed" => Observed,
        "account" => Account,
        "unsupported-host" => UnsupportedHost,
        "password-metadata" => PasswordMetadata,
        "packaged-tools" => PackagedTools,
        "mandatory-policy" => MandatoryPolicy,
        "display-availability" => DisplayAvailability,
        _ => Unknown,
    }
}

fn command(display: u8, width: u16, height: u16, depth: u8) -> Option<String> {
    let port = display_port(display)?;
    if !(320..=4096).contains(&width)
        || !(240..=4096).contains(&height)
        || super::Size::checked(width, height).is_err()
        || !matches!(depth, 16 | 24 | 32)
    {
        return None;
    }
    Some(format!(
        "display={display}\nport={port}\ngeometry={width}x{height}\ndepth={depth}\nread_only=0\n{CHECKS}\n{START}"
    ))
}

#[uniffi::export]
impl Session {
    /// A point-in-time check for the selected display, not authority to start it.
    pub async fn vnc_start_readiness(
        self: Arc<Self>,
        display: u8,
    ) -> Result<VncStartReadiness, RemoteError> {
        let port = display_port(display).ok_or(RemoteError::Failed)?;
        let query = check_command(display).ok_or(RemoteError::Failed)?;
        let result = self.clone().read_streams(query).await?;
        if !self.connected() {
            return Err(RemoteError::Offline);
        }
        Ok(if !result.truncated && result.stderr.is_empty() {
            parse_readiness(&result.stdout, port)
        } else {
            VncStartReadiness::Unknown
        })
    }

    /// Preparation never connects to the target or starts a session.
    /// Existing single-use review and SSH retirement rules guard execution.
    pub fn prepare_vnc_start(
        self: Arc<Self>,
        display: u8,
        width: u16,
        height: u16,
        depth: u8,
    ) -> Option<Arc<ReviewedTask>> {
        self.review(command(display, width, height, depth)?, None)
    }
}
#[test]
fn only_reviewed_owned_renderable_display_shapes_can_be_prepared() {
    let plan = command(1, 1920, 1080, 24).unwrap();
    assert!(plan.starts_with("display=1\nport=5901\ngeometry=1920x1080\ndepth=24\n"));
    assert!(plan.contains("-localhost yes"));
    assert!(plan.contains("-SecurityTypes VncAuth"));
    assert!(plan.contains("policy_clear && available"));
    assert!(plan.contains("Owned IPv4 loopback TigerVNC listener observed"));
    assert!(!plan.contains("sudo"));
    for (display, width, height, depth) in [
        (0, 1920, 1080, 24),
        (100, 1920, 1080, 24),
        (1, 319, 1080, 24),
        (1, 1920, 239, 24),
        (1, 4096, 4096, 24),
        (1, 1920, 1080, 8),
    ] {
        assert!(command(display, width, height, depth).is_none());
    }
}

#[test]
fn readiness_checks_only_the_selected_display_without_invoking_the_wrapper() {
    let read = check_command(7).unwrap();
    assert!(read.starts_with("display=7\nport=5907\nread_only=1\n"));
    let launch = command(7, 1920, 1080, 24).unwrap();
    assert!(launch.contains(&["read_only=0\n", CHECKS].concat()));
    assert!(read.contains(CHECKS));
    assert!(read.contains("ss -H -ltn"));
    assert!(!read.contains(START));
    for denied in [
        " -dry-run ",
        "-PasswordFile",
        "apt-get",
        "systemctl",
        "sudo ",
    ] {
        assert!(!read.contains(denied));
    }
    for boundary in [0, 100, 255] {
        assert!(check_command(boundary).is_none());
    }
    assert!(
        check_command(99)
            .unwrap()
            .starts_with("display=99\nport=5999\n")
    );
}

#[test]
fn status_tokens_never_authorize_another_display_or_incomplete_output() {
    use VncStartReadiness::*;
    for (value, expected) in [
        ("observed", Observed),
        ("account", Account),
        ("unsupported-host", UnsupportedHost),
        ("password-metadata", PasswordMetadata),
        ("packaged-tools", PackagedTools),
        ("mandatory-policy", MandatoryPolicy),
        ("display-availability", DisplayAvailability),
    ] {
        let result = format!("vnc-start-readiness/1 5907 {value}\n");
        assert_eq!(parse_readiness(&result, 5907), expected);
        assert_eq!(parse_readiness(&result, 5908), Unknown);
    }
    for output in [
        "",
        "vnc-start-readiness/1 5907 observed",
        "vnc-start-readiness/1 05907 observed\n",
        "vnc-start-readiness/1 5907 observed\r\n",
        "vnc-start-readiness/1 5907 observed\n\n",
        "vnc-start-readiness/1 5907 ready\n",
        "banner\nvnc-start-readiness/1 5907 observed\n",
    ] {
        assert_eq!(parse_readiness(output, 5907), Unknown);
    }
}
