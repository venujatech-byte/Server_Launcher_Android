//! Inert TERM=dumb display. Never execute or respond to control strings.
use super::{Failed, Offline, Result, hidden};
use std::{collections::VecDeque, sync::Mutex, time::Duration};
use tokio::{
    sync::Notify,
    time::{Instant, timeout_at},
};

pub(super) const CHUNK: usize = 4096;
const QUEUE: usize = 8;
const DISPLAY_WAIT: Duration = Duration::from_secs(2);

#[derive(Clone, Copy)]
pub(super) enum End {
    Normal,
    Lost,
    Failed,
}

#[derive(Default)]
struct Queue {
    chunks: VecDeque<String>,
    end: Option<End>,
}

#[derive(Default)]
pub(super) struct Output {
    storage: Mutex<Queue>,
    changed: Notify,
    space: Notify,
}

impl Output {
    pub(super) async fn push(&self, text: String) -> bool {
        if text.len() > CHUNK + 3 {
            return false;
        }
        // One producer and one consumer. A notification before either future
        // polls is retained as a permit; the counted queue remains authoritative.
        let mut deadline = None;
        loop {
            let space = self.space.notified();
            {
                let mut state = self.storage.lock().unwrap();
                if state.end.is_some() {
                    return false;
                }
                if state.chunks.len() < QUEUE {
                    state.chunks.push_back(text);
                    drop(state);
                    self.changed.notify_one();
                    return true;
                }
            }
            // Leave the uncongested path timer-free. A notification never
            // extends this chunk's original deadline.
            let deadline = *deadline.get_or_insert_with(|| Instant::now() + DISPLAY_WAIT);
            if timeout_at(deadline, space).await.is_err() || Instant::now() >= deadline {
                return false;
            }
        }
    }

    #[cfg(test)]
    pub(super) fn full(&self) -> bool {
        self.storage.lock().unwrap().chunks.len() == QUEUE
    }

    pub(super) fn finish(&self, end: End) {
        let mut state = self.storage.lock().unwrap();
        if !matches!(end, End::Normal) {
            state.chunks.clear();
            state.end = Some(end);
        } else if state.end.is_none() {
            state.end = Some(end);
        }
        drop(state);
        self.changed.notify_one();
        self.space.notify_one();
    }

    fn pop(&self) -> Option<Result<Option<String>>> {
        let mut state = self.storage.lock().unwrap();
        let was_full = state.chunks.len() == QUEUE;
        if let Some(text) = state.chunks.pop_front() {
            drop(state);
            if was_full {
                self.space.notify_one();
            }
            return Some(Ok(Some(text)));
        }
        state.end.map(|end| match end {
            End::Normal => Ok(None),
            End::Lost => Err(Offline),
            End::Failed => Err(Failed),
        })
    }

    pub(super) async fn next(&self) -> Result<Option<String>> {
        // Only one next_output may wait. Notify retains one permit if it's not
        // polled yet, and the next turn always checks the counted queue first.
        loop {
            let notified = self.changed.notified();
            if let Some(result) = self.pop() {
                return result;
            }
            notified.await;
        }
    }
}

#[derive(Default)]
enum Escape {
    #[default]
    Plain,
    Esc,
    Csi,
    ControlString {
        osc: bool,
        esc: bool,
    },
}

#[derive(Default)]
pub(super) struct Display {
    state: Escape,
    carry: [u8; 3],
    pending: usize,
}

impl Display {
    pub(super) fn decode(&mut self, chunk: &[u8]) -> String {
        debug_assert!(chunk.len() <= CHUNK);
        let mut storage = [0; CHUNK + 3];
        storage[..self.pending].copy_from_slice(&self.carry[..self.pending]);
        storage[self.pending..self.pending + chunk.len()].copy_from_slice(chunk);
        let mut bytes = &storage[..self.pending + chunk.len()];
        self.pending = 0;
        let mut output = String::with_capacity(bytes.len());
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

    fn visible(&mut self, text: &str, output: &mut String) {
        use Escape::*;
        for ch in text.chars() {
            self.state = match (&self.state, ch) {
                (Plain, '\x1b') => Esc,
                (Plain, '\u{009b}') | (Esc, '[') => Csi,
                (Plain, '\u{009d}') | (Esc, ']') => ControlString {
                    osc: true,
                    esc: false,
                },
                (Plain, '\u{0090}' | '\u{0098}' | '\u{009e}' | '\u{009f}')
                | (Esc, 'P' | 'X' | '^' | '_') => ControlString {
                    osc: false,
                    esc: false,
                },
                (Plain, '\n' | '\t') => {
                    output.push(ch);
                    Plain
                }
                (Plain, _) => {
                    if !hidden(ch) {
                        output.push(ch);
                    }
                    Plain
                }
                (Esc, '\x1b' | '\x20'..='\x2f') | (Csi, '\x1b') => Esc,
                (Esc, _) | (Csi, '\x40'..='\x7e') => Plain,
                (Csi, _) => Csi,
                (ControlString { .. }, '\u{009c}')
                | (ControlString { esc: true, .. }, '\\')
                | (ControlString { osc: true, .. }, '\x07') => Plain,
                (ControlString { osc, .. }, _) => ControlString {
                    osc: *osc,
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
            .map(|chunk| display.decode(chunk))
            .collect();
        assert_eq!(text, "A東京BCD\n");
        assert_eq!(display.decode(b"ok\xffmore\x00"), "okmore");
    }

    #[tokio::test]
    async fn full_queue_waits_for_one_slot_without_dropping_or_overflowing() {
        use std::task::Poll;

        let output = Output::default();
        assert!(!output.push("x".repeat(CHUNK + 4)).await);
        for n in 0..QUEUE {
            assert!(output.push(n.to_string()).await);
        }
        let extra = output.push("extra".into());
        tokio::pin!(extra);
        std::future::poll_fn(|cx| {
            assert!(extra.as_mut().poll(cx).is_pending());
            Poll::Ready(())
        })
        .await;
        assert!(output.full());
        assert_eq!(output.next().await.unwrap().as_deref(), Some("0"));
        assert!(extra.await);
        assert!(output.full());
        for n in 1..QUEUE {
            assert_eq!(output.next().await.unwrap().unwrap(), n.to_string());
        }
        assert_eq!(output.next().await.unwrap().as_deref(), Some("extra"));
    }

    #[tokio::test]
    async fn normal_close_drains_but_revocation_wipes_and_unblocks() {
        use std::task::Poll;

        let output = Output::default();
        for _ in 0..QUEUE {
            assert!(output.push("line".into()).await);
        }
        let extra = output.push("extra".into());
        tokio::pin!(extra);
        std::future::poll_fn(|cx| {
            assert!(extra.as_mut().poll(cx).is_pending());
            Poll::Ready(())
        })
        .await;
        output.finish(End::Lost);
        assert!(!extra.await);
        assert!(matches!(output.next().await, Err(Offline)));
        let output = Output::default();
        assert!(output.push("last".into()).await);
        output.finish(End::Normal);
        assert_eq!(output.next().await.unwrap().as_deref(), Some("last"));
        assert_eq!(output.next().await.unwrap(), None);
    }
}
