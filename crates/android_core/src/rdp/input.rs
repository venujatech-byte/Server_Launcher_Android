//! One caller-approved action per write, possibly several PDUs. The
//! shared DesktopViewer enforces view-only and coordinate checks first.
use super::{Failed, Result};
use crate::desktop::Input;
use ironrdp::{
    core::{Encode, encode_vec},
    pdu::input::{
        fast_path::{FastPathInput, FastPathInputEvent as Event, KeyboardFlags as Key},
        mouse::{MousePdu, PointerFlags as Mouse},
    },
};

pub(super) fn encode(input: Input) -> Result<Vec<u8>> {
    let events = match input {
        Input::Text(chars) => return unicode(&chars),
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
        Input::MovePointer { x, y } => vec![Event::MouseEvent(MousePdu {
            flags: Mouse::MOVE,
            x_position: x,
            y_position: y,
            number_of_wheel_rotation_units: 0,
        })],
        Input::SwitchWindows => vec![
            Event::KeyboardEvent(Key::empty(), 0x38),
            Event::KeyboardEvent(Key::empty(), 0x0f),
            Event::KeyboardEvent(Key::RELEASE, 0x0f),
            Event::KeyboardEvent(Key::RELEASE, 0x38),
        ],
        Input::TerminalShortcut => vec![
            Event::KeyboardEvent(Key::empty(), 0x1d),
            Event::KeyboardEvent(Key::empty(), 0x38),
            Event::KeyboardEvent(Key::empty(), 0x14),
            Event::KeyboardEvent(Key::RELEASE, 0x14),
            Event::KeyboardEvent(Key::RELEASE, 0x38),
            Event::KeyboardEvent(Key::RELEASE, 0x1d),
        ],
        Input::PasteClipboard => vec![
            Event::KeyboardEvent(Key::empty(), 0x1d),
            Event::KeyboardEvent(Key::empty(), 0x2f),
            Event::KeyboardEvent(Key::RELEASE, 0x2f),
            Event::KeyboardEvent(Key::RELEASE, 0x1d),
        ],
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

// Follow the desktop client's UTF-16 make/break order. Never split a
// surrogate pair across PDUs. Encode the complete line before any I/O.
fn unicode(chars: &[char]) -> Result<Vec<u8>> {
    let mut bytes = Vec::with_capacity(12 * chars.len() + 12);
    for chunk in chars.chunks(FastPathInput::MAX_EVENTS / 4) {
        let mut events = Vec::with_capacity(4 * chunk.len());
        for ch in chunk {
            let mut buffer = [0; 2];
            let units = ch.encode_utf16(&mut buffer);
            for &unit in units.iter() {
                events.push(Event::UnicodeKeyboardEvent(Key::empty(), unit));
            }
            for &unit in units.iter().rev() {
                events.push(Event::UnicodeKeyboardEvent(Key::RELEASE, unit));
            }
        }
        let pdu = FastPathInput::new(events).map_err(|_| Failed)?;
        let offset = bytes.len();
        bytes.resize(offset + pdu.size(), 0);
        ironrdp::core::encode(&pdu, &mut bytes[offset..]).map_err(|_| Failed)?;
    }
    Ok(bytes)
}
