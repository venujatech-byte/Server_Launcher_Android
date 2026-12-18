//! First reviewed TigerVNC mutation: start one new, account-owned Debian
//! display. Not a password setter, package installer or ownership guess.
use crate::{ssh::Session, tasks::ReviewedTask};
use std::sync::Arc;

const START: &str = include_str!("vnc_start.sh");

fn command(display: u8, width: u16, height: u16, depth: u8) -> Option<String> {
    if !(1..=99).contains(&display)
        || !(320..=4096).contains(&width)
        || !(240..=4096).contains(&height)
        || super::Size::checked(width, height).is_err()
        || !matches!(depth, 16 | 24 | 32)
    {
        return None;
    }
    let port = 5900 + u16::from(display);
    Some(format!(
        "display={display}\nport={port}\ngeometry={width}x{height}\ndepth={depth}\n{START}"
    ))
}

#[uniffi::export]
impl Session {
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
