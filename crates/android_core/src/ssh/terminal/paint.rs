//! Strict, display-only SSH PTY text decoding. Only plain-line whitespace
//! and carriage returns cross the display boundary; no links, replies or events.
use super::CHUNK;

const MAX_SPANS: usize = 64;

#[derive(Debug, PartialEq, Eq)]
pub(super) struct ColorSpan {
    pub start: u32,
    pub end: u32,
    /// 1..=8 basic palette; 9..=16 bright palette; no span means default.
    pub color: u8,
}

#[derive(Default)]
pub(super) struct Paint {
    pub text: String,
    pub spans: Vec<ColorSpan>,
    units: u32,
    plain: bool,
}

impl Paint {
    fn push(&mut self, ch: char, color: u8) {
        let start = self.units;
        let end = start + ch.len_utf16() as u32;
        self.units = end;
        self.text.push(ch);
        if color == 0 || self.plain {
            return;
        }
        if let Some(last) = self.spans.last_mut()
            && last.color == color
            && last.end == start
        {
            last.end = end;
        } else if self.spans.len() == MAX_SPANS {
            // Adversarial alternation cannot multiply rendering allocations.
            // Leave all text readable after the cap; no partial misleading colors.
            self.spans.clear();
            self.plain = true;
        } else {
            self.spans.push(ColorSpan { start, end, color });
        }
    }
}

#[derive(Default)]
struct Sgr {
    bytes: [u8; 12],
    used: usize,
    rejected: bool,
}

impl Sgr {
    fn push(&mut self, ch: char) {
        if self.used == self.bytes.len() || !matches!(ch, '0'..='9' | ';') {
            self.rejected = true;
        } else if !self.rejected {
            self.bytes[self.used] = ch as u8;
            self.used += 1;
        }
    }

    fn color(&self, mut color: u8) -> Option<u8> {
        if self.rejected {
            return None;
        }
        for param in self.bytes[..self.used].split(|b| *b == b';') {
            color = match param {
                b"" | b"0" | b"39" => 0,
                [b'3', n @ b'0'..=b'7'] => n - b'0' + 1,
                [b'9', n @ b'0'..=b'7'] => n - b'0' + 9,
                // Intensity is not a supported visual attribute. These
                // two common flags are harmless, unlike extended color groups.
                b"1" | b"22" => color,
                _ => return None,
            };
        }
        Some(color)
    }
}

fn is_hidden(ch: char) -> bool {
    // Preserve the same filtering as the normal production decoder.
    crate::tasks::hidden(ch)
}

#[derive(Default)]
enum Escape {
    #[default]
    Plain,
    Esc,
    Csi(Sgr),
    ControlString {
        osc: bool,
        esc: bool,
    },
}

#[derive(Default)]
pub(super) struct Display {
    color: u8,
    state: Escape,
    carry: [u8; 3],
    pending: usize,
}

impl Display {
    pub(super) fn decode(&mut self, chunk: &[u8]) -> Paint {
        debug_assert!(chunk.len() <= CHUNK);
        let mut storage = [0; CHUNK + 3];
        storage[..self.pending].copy_from_slice(&self.carry[..self.pending]);
        storage[self.pending..self.pending + chunk.len()].copy_from_slice(chunk);
        let mut bytes = &storage[..self.pending + chunk.len()];
        self.pending = 0;
        let mut output = Paint {
            text: String::with_capacity(bytes.len()),
            ..Paint::default()
        };
        loop {
            match std::str::from_utf8(bytes) {
                Ok(text) => {
                    self.visible(text, &mut output);
                    break;
                }
                Err(error) => {
                    let (valid, rest) = bytes.split_at(error.valid_up_to());
                    if let Ok(text) = std::str::from_utf8(valid) {
                        self.visible(text, &mut output);
                    }
                    if let Some(n) = error.error_len() {
                        bytes = &rest[n..];
                    } else {
                        self.carry[..rest.len()].copy_from_slice(rest);
                        self.pending = rest.len();
                        break;
                    }
                }
            }
        }
        output
    }

    fn visible(&mut self, text: &str, output: &mut Paint) {
        use Escape::*;
        for ch in text.chars() {
            self.state = match (std::mem::take(&mut self.state), ch) {
                (Plain, '\x1b') => Esc,
                (Plain, '\u{009b}') | (Esc, '[') => Csi(Sgr::default()),
                (Plain, '\u{009d}') | (Esc, ']') => ControlString {
                    osc: true,
                    esc: false,
                },
                (Plain, '\u{0090}' | '\u{0098}' | '\u{009e}' | '\u{009f}')
                | (Esc, 'P' | 'X' | '^' | '_') => ControlString {
                    osc: false,
                    esc: false,
                },
                (Plain, '\n' | '\t' | '\r') => {
                    output.push(ch, self.color);
                    Plain
                }
                (Plain, _) => {
                    if !is_hidden(ch) {
                        output.push(ch, self.color);
                    }
                    Plain
                }
                (Esc, '\x1b' | '\x20'..='\x2f') | (Csi(_), '\x1b') => Esc,
                (Csi(sgr), 'm') => {
                    if let Some(color) = sgr.color(self.color) {
                        self.color = color;
                    }
                    Plain
                }
                (Esc, _) | (Csi(_), '\x40'..='\x7e') => Plain,
                (Csi(mut sgr), value) => {
                    sgr.push(value);
                    Csi(sgr)
                }
                (ControlString { .. }, '\u{009c}')
                | (ControlString { esc: true, .. }, '\\')
                | (ControlString { osc: true, .. }, '\x07') => Plain,
                (ControlString { osc, .. }, _) => ControlString {
                    osc,
                    esc: ch == '\x1b',
                },
            };
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn split_utf8_and_escape_strings_remain_inert() {
        let mut display = Display::default();
        let source =
            "A東京\x1b[31mB\x1b]52;inert\x1b\\C\u{0090}hidden\x07still hidden\u{009c}D\u{202e}\r\n";
        let text: String = source
            .as_bytes()
            .chunks(1)
            .map(|chunk| display.decode(chunk).text)
            .collect();
        assert_eq!(text, "A東京BCD\r\n");
        assert_eq!(display.decode(b"ok\xffmore\x00").text, "okmore");
    }

    #[test]
    fn preserves_color_across_split_utf8_and_split_sgr_with_utf16_offsets() {
        let mut decoder = Display::default();
        assert_eq!(decoder.decode(b"plain\x1b[1;3").text, "plain");
        assert!(decoder.decode(b"1m\xf0\x9f").text.is_empty());
        let next = decoder.decode(b"\x98\x80a\x1b[39mz");
        assert_eq!(next.text, "😀az");
        assert_eq!(
            next.spans,
            [ColorSpan {
                start: 0,
                end: 3,
                color: 2
            }]
        );
    }

    #[test]
    fn drops_osc_dcs_queries_cursor_commands_and_malformed_style() {
        let mut decoder = Display::default();
        let mut seen = String::new();
        let mut styles = Vec::new();
        let hostile = b"\x1b]52;c;aGVsbG8=\x07\x1b]8;;https://other.invalid\x1b\\\x1bPpayload\x1b\\\x1b[6n\x1b[c\x1b[2J\x1b[38;5;31mA\x1b[1234567891234mB\x1b[?31mC\x1b[96mD";
        for part in hostile.chunks(1) {
            let paint = decoder.decode(part);
            seen.push_str(&paint.text);
            styles.extend(paint.spans.iter().map(|span| span.color));
        }
        assert_eq!(seen, "ABCD");
        assert_eq!(styles, [15]);
    }

    #[test]
    fn only_plain_state_carriage_returns_survive_packet_splits() {
        let source = b"42%\r\x1b]52;c;hidden\rtail\x07\x1bPfoo\rbar\x1b\\58%\r\n";
        for split in 0..=source.len() {
            let mut decoder = Display::default();
            let mut seen = decoder.decode(&source[..split]).text;
            seen.push_str(&decoder.decode(&source[split..]).text);
            assert_eq!(seen, "42%\r58%\r\n");
        }
    }

    #[test]
    fn caps_color_segments_without_losing_plain_text_or_next_packet_color() {
        let mut decoder = Display::default();
        let source = "\x1b[31ma\x1b[32mb".repeat(33);
        let paint = decoder.decode(source.as_bytes());
        assert_eq!(paint.text, "ab".repeat(33));
        assert!(paint.spans.is_empty());
        assert_eq!(
            decoder.decode(b"c").spans,
            [ColorSpan {
                start: 0,
                end: 1,
                color: 3
            }]
        );
    }
}
