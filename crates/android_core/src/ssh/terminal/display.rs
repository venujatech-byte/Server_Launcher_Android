//! Inert TERM=dumb display. Never execute or respond to control strings.
use super::{Failed, Offline, Result, TerminalDisplay};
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
    chunks: VecDeque<TerminalDisplay>,
    end: Option<End>,
}

#[derive(Default)]
pub(super) struct Output {
    storage: Mutex<Queue>,
    changed: Notify,
    space: Notify,
}

impl Output {
    pub(super) async fn push(&self, frame: TerminalDisplay) -> bool {
        if frame.text.len() > CHUNK + 3 {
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
                    state.chunks.push_back(frame);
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

    fn pop(&self) -> Option<Result<Option<TerminalDisplay>>> {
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

    pub(super) async fn next(&self) -> Result<Option<TerminalDisplay>> {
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

#[cfg(test)]
mod tests {
    use super::*;

    fn plain(text: impl Into<String>) -> TerminalDisplay {
        TerminalDisplay {
            text: text.into(),
            colors: Vec::new(),
        }
    }

    #[tokio::test]
    async fn full_queue_waits_for_one_slot_without_dropping_or_overflowing() {
        use std::task::Poll;

        let output = Output::default();
        assert!(!output.push(plain("x".repeat(CHUNK + 4))).await);
        for n in 0..QUEUE {
            assert!(output.push(plain(n.to_string())).await);
        }
        let extra = output.push(plain("extra"));
        tokio::pin!(extra);
        std::future::poll_fn(|cx| {
            assert!(extra.as_mut().poll(cx).is_pending());
            Poll::Ready(())
        })
        .await;
        assert!(output.full());
        assert_eq!(
            output
                .next()
                .await
                .unwrap()
                .as_ref()
                .map(|frame| frame.text.as_str()),
            Some("0")
        );
        assert!(extra.await);
        assert!(output.full());
        for n in 1..QUEUE {
            assert_eq!(output.next().await.unwrap().unwrap().text, n.to_string());
        }
        assert_eq!(
            output
                .next()
                .await
                .unwrap()
                .as_ref()
                .map(|frame| frame.text.as_str()),
            Some("extra")
        );
    }

    #[tokio::test]
    async fn normal_close_drains_but_revocation_wipes_and_unblocks() {
        use std::task::Poll;

        let output = Output::default();
        for _ in 0..QUEUE {
            assert!(output.push(plain("line")).await);
        }
        let extra = output.push(plain("extra"));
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
        assert!(output.push(plain("last")).await);
        output.finish(End::Normal);
        assert_eq!(
            output
                .next()
                .await
                .unwrap()
                .as_ref()
                .map(|frame| frame.text.as_str()),
            Some("last")
        );
        assert!(output.next().await.unwrap().is_none());
    }
}
