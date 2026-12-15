//! One caller-approved press or tap per Fast-Path input message. The
//! shared DesktopViewer enforces view-only and coordinate checks first.
use super::{Failed, Result};
use crate::desktop::Input;
use ironrdp::{
    core::encode_vec,
    pdu::input::{
        fast_path::{FastPathInput, FastPathInputEvent as Event, KeyboardFlags as Key},
        mouse::{MousePdu, PointerFlags as Mouse},
    },
};

pub(super) fn encode(input: Input) -> Result<Vec<u8>> {
    let events = match input {
        Input::Click { x, y, button } => {
            let mouse = |flags, units| {
                Event::MouseEvent(MousePdu {
                    flags,
                    x_position: x,
                    y_position: y,
                    number_of_wheel_rotation_units: units,
                })
            };
            let moved = mouse(Mouse::MOVE, 0);
            match button {
                1 | 3 => {
                    let flag = if button == 1 {
                        Mouse::LEFT_BUTTON
                    } else {
                        Mouse::RIGHT_BUTTON
                    };
                    vec![moved, mouse(flag | Mouse::DOWN, 0), mouse(flag, 0)]
                }
                4 | 5 => vec![
                    moved,
                    mouse(Mouse::VERTICAL_WHEEL, if button == 4 { 120 } else { -120 }),
                ],
                _ => return Err(Failed),
            }
        }
        Input::Press(key @ 32..=126) => vec![
            Event::UnicodeKeyboardEvent(Key::empty(), key as u16),
            Event::UnicodeKeyboardEvent(Key::RELEASE, key as u16),
        ],
        Input::Press(key) => {
            let (code, flags) = match key {
                0xff08 => (0x0e, Key::empty()),
                0xff09 => (0x0f, Key::empty()),
                0xff0d => (0x1c, Key::empty()),
                0xff1b => (0x01, Key::empty()),
                0xff51 => (0x4b, Key::EXTENDED),
                0xff52 => (0x48, Key::EXTENDED),
                0xff53 => (0x4d, Key::EXTENDED),
                0xff54 => (0x50, Key::EXTENDED),
                0xffff => (0x53, Key::EXTENDED),
                _ => return Err(Failed),
            };
            vec![
                Event::KeyboardEvent(flags, code),
                Event::KeyboardEvent(flags | Key::RELEASE, code),
            ]
        }
    };
    encode_vec(&FastPathInput::new(events).map_err(|_| Failed)?).map_err(|_| Failed)
}
