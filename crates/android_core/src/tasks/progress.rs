//! Optional in-memory tail for explicitly admitted work. Previewing never starts a
//! reader, a timer or another SSH channel. Only the admitted run owns a lease.
use super::ReviewedTask;
use std::{
    collections::VecDeque,
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
    },
};
use zeroize::Zeroize;

const LIMIT: usize = 128 * 1024;

#[derive(uniffi::Record)]
pub struct DockerProgress {
    pub revision: u64,
    pub stdout: String,
    pub stderr: String,
    pub truncated: bool,
}

#[derive(Default)]
struct Tail(VecDeque<u8>);

impl Tail {
    fn append(&mut self, bytes: &[u8]) -> bool {
        if self.0.capacity() == 0 {
            self.0.reserve_exact(LIMIT);
        }
        let old = self.0.len();
        let keep = LIMIT.saturating_sub(bytes.len());
        self.0.drain(..old.saturating_sub(keep));
        self.0.extend(&bytes[bytes.len().saturating_sub(LIMIT)..]);
        bytes.len() > LIMIT - old
    }

    fn text(&mut self) -> String {
        String::from_utf8_lossy(self.0.make_contiguous()).into_owned()
    }
}

impl Drop for Tail {
    fn drop(&mut self) {
        let (left, right) = self.0.as_mut_slices();
        left.zeroize();
        right.zeroize();
    }
}

#[derive(Default)]
struct Window {
    revision: u64,
    out: Tail,
    err: Tail,
    truncated: bool,
}

#[derive(Default)]
enum Phase {
    #[default]
    Off,
    Armed,
    Live(Window),
    Closed,
}

#[derive(Default)]
pub(super) struct Follow(Mutex<Phase>);

pub(super) struct Lease(Arc<Follow>);

impl Drop for Lease {
    fn drop(&mut self) {
        // Retire the tails even if the Kotlin future is abandoned, or the
        // underlying SSH task has not yet observed its cancellation.
        self.0.retire();
    }
}

impl Follow {
    pub(super) fn arm(&self, used: &AtomicBool) -> bool {
        let Ok(mut state) = self.0.lock() else {
            return false;
        };
        if used.load(Ordering::Acquire) || !matches!(*state, Phase::Off) {
            return false;
        }
        *state = Phase::Armed;
        true
    }

    pub(super) fn start(self: &Arc<Self>) -> Option<Lease> {
        let mut state = self.0.lock().ok()?;
        if !matches!(*state, Phase::Armed) {
            return None;
        }
        *state = Phase::Live(Window::default());
        Some(Lease(self.clone()))
    }

    pub(super) fn append(&self, stderr: bool, data: &[u8]) {
        if data.is_empty() {
            return;
        }
        if let Ok(mut state) = self.0.lock()
            && let Phase::Live(window) = &mut *state
        {
            let stream = if stderr {
                &mut window.err
            } else {
                &mut window.out
            };
            window.truncated |= stream.append(data);
            window.revision = window.revision.saturating_add(1);
        }
    }

    pub(super) fn retire(&self) {
        *self.0.lock().unwrap_or_else(|e| e.into_inner()) = Phase::Closed;
    }

    pub(super) fn poll(&self, after: u64) -> Option<DockerProgress> {
        let mut state = self.0.lock().ok()?;
        let Phase::Live(window) = &mut *state else {
            return None;
        };
        if window.revision <= after {
            return None;
        }
        Some(DockerProgress {
            revision: window.revision,
            stdout: window.out.text(),
            stderr: window.err.text(),
            truncated: window.truncated,
        })
    }
}

#[uniffi::export]
impl ReviewedTask {
    /// Must be called before run(). This is not approval to run the job.
    pub fn enable_docker_progress(&self) -> bool {
        self.progress.as_ref().is_some_and(|follow| {
            !self.approval.expired()
                && self
                    .session
                    .upgrade()
                    .is_some_and(|session| session.connected())
                && follow.arm(&self.approval.used)
        })
    }

    /// Null if unchanged or inactive. Each response replaces the previous
    /// snapshot, never append it. Only run() can return the actual exit code.
    pub fn docker_progress(&self, after_revision: u64) -> Option<DockerProgress> {
        let follow = self.progress.as_ref()?;
        let session = self.session.upgrade()?;
        if !session.connected() {
            return None;
        }
        let snapshot = follow.poll(after_revision)?;
        session.connected().then_some(snapshot)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn opt_in_precedes_claim_and_revisions_replace_instead_of_appending() {
        let live = Arc::new(Follow::default());
        let used = AtomicBool::new(false);
        assert!(live.start().is_none());
        assert!(live.arm(&used));
        assert!(!live.arm(&used));
        live.append(true, b"ignored before confirmation");
        assert!(live.poll(0).is_none());
        used.store(true, Ordering::Release);
        let lease = live.start().unwrap();
        live.append(false, b"output\n");
        live.append(true, b"#1 [1/2] RUN test\n");
        let initial = live.poll(0).unwrap();
        assert_eq!(initial.revision, 2);
        assert_eq!(initial.stdout, "output\n");
        assert!(!initial.truncated);
        assert!(live.poll(initial.revision).is_none());
        live.append(true, b"#1 DONE 2.1s\n");
        let next = live.poll(initial.revision).unwrap();
        assert_eq!(next.stderr, "#1 [1/2] RUN test\n#1 DONE 2.1s\n");
        assert_eq!(next.stdout, initial.stdout);
        assert_eq!(next.revision, 3);
        drop(lease);
        live.append(false, b"late");
        assert!(live.poll(0).is_none());
        assert!(live.start().is_none());
        assert!(!live.arm(&used));
        assert!(!Follow::default().arm(&used));
    }

    #[test]
    fn bounded_streams_survive_unaligned_utf8_packets_and_large_tails() {
        let follow = Arc::new(Follow::default());
        assert!(follow.arm(&AtomicBool::new(false)));
        let _lease = follow.start().unwrap();
        follow.append(false, &vec![b'X'; LIMIT]);
        assert!(!follow.poll(0).unwrap().truncated);
        follow.append(false, b"\xe2\x82");
        follow.append(false, b"\xac");
        follow.append(true, &vec![b'Y'; LIMIT * 3]);
        let seen = follow.poll(0).unwrap();
        assert!(seen.truncated);
        assert_eq!(seen.stdout.len(), LIMIT);
        assert!(seen.stdout.ends_with('€'));
        assert_eq!(seen.stderr.len(), LIMIT);
        assert!(seen.stderr.bytes().all(|b| b == b'Y'));
    }

    #[test]
    fn cancelled_future_drops_the_lease_even_with_an_outstanding_writer() {
        crate::RUNTIME.block_on(async {
            let viewer = Arc::new(Follow::default());
            assert!(viewer.arm(&AtomicBool::new(false)));
            let writer = viewer.clone();
            let (send, ready) = tokio::sync::oneshot::channel();
            let work = tokio::spawn(async move {
                let _lease = writer.start().unwrap();
                writer.append(true, b"fixture");
                send.send(()).unwrap();
                std::future::pending::<()>().await;
            });
            ready.await.unwrap();
            assert_eq!(viewer.poll(0).unwrap().stderr, "fixture");
            work.abort();
            assert!(work.await.unwrap_err().is_cancelled());
            assert!(viewer.poll(0).is_none());
        });
    }
}
