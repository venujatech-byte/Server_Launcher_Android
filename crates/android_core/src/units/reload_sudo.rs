//! Only one fixed system manager operation. A refusal offer needs a typed
//! pre-mutation D-Bus error and a complete, authenticated SSH response.
use crate::{
    ssh::{RemoteError, Session},
    store::project_epoch,
    tasks::{ReviewedTask, TaskResult},
};
use std::{
    sync::{
        Arc, Weak,
        atomic::{AtomicBool, Ordering},
    },
    time::{Duration, Instant},
};

const GDBUS_ATTEMPT: &str = "systemd-reload/1 gdbus\n";
pub(super) const AUTH_REQUIRED: &str = "Error: GDBus.Error:org.freedesktop.DBus.Error.InteractiveAuthorizationRequired: Interactive authentication required.\n";
const ELEVATED: &str = "exec /usr/bin/env -i PATH=/usr/bin:/bin LC_ALL=C SYSTEMD_COLORS=0 /usr/bin/sudo -n -- /usr/bin/systemctl --system --no-pager --no-ask-password daemon-reload";
const NORMAL: &str = r#"if [ -x /usr/bin/gdbus ]; then
    printf '%s\n' 'systemd-reload/1 gdbus'
    exec /usr/bin/env -i PATH=/usr/bin:/bin LC_ALL=C /usr/bin/gdbus call --system --timeout 90 --dest org.freedesktop.systemd1 --object-path /org/freedesktop/systemd1 --method org.freedesktop.systemd1.Manager.Reload
fi
exec /usr/bin/env -i PATH=/usr/bin:/bin LC_ALL=C SYSTEMD_COLORS=0 /usr/bin/systemctl --system --no-pager --no-ask-password daemon-reload"#;

fn explicit_refusal(result: &TaskResult) -> bool {
    // Only the direct fixed GDBus operation can produce an offer. systemd
    // checks authorization before setting the Reload objective; the specific
    // D-Bus authorization error is returned before the method takes effect.
    result.exit_code == 1
        && !result.truncated
        && result.stdout == GDBUS_ATTEMPT
        && result.stderr == AUTH_REQUIRED
}

pub(super) struct Offer {
    created: Instant,
    epoch: u64,
    consumed: AtomicBool,
}

impl Offer {
    pub(super) fn new(epoch: u64) -> Self {
        Self {
            created: Instant::now(),
            epoch,
            consumed: AtomicBool::new(false),
        }
    }

    fn available(&self, epoch: u64) -> bool {
        !self.consumed.load(Ordering::Acquire)
            && self.epoch == epoch
            && self.created.elapsed() < Duration::from_secs(60)
    }

    pub(super) fn claim(&self, epoch: u64) -> bool {
        self.available(epoch) && !self.consumed.swap(true, Ordering::AcqRel)
    }

    pub(super) fn retire(&self) {
        self.consumed.store(true, Ordering::Release);
    }
}

#[derive(uniffi::Object)]
pub struct SystemManagerReloadSudo {
    session: Weak<Session>,
    offer: Offer,
}

#[uniffi::export]
impl SystemManagerReloadSudo {
    pub fn retire(&self) {
        self.offer.retire();
    }

    /// A fresh one-use normal confirmation is still required before any command runs.
    pub fn prepare(&self) -> Option<Arc<ReviewedTask>> {
        if !self.offer.claim(project_epoch()) {
            return None;
        }
        self.session
            .upgrade()?
            .review_complete_stderr(ELEVATED.into())
    }
}

#[derive(uniffi::Record)]
pub struct SystemManagerReloadResult {
    pub output: TaskResult,
    pub sudo: Option<Arc<SystemManagerReloadSudo>>,
}

#[derive(uniffi::Object)]
pub struct ReviewedSystemManagerReload {
    session: Weak<Session>,
    task: Arc<ReviewedTask>,
    epoch: u64,
}

#[uniffi::export]
impl ReviewedSystemManagerReload {
    pub fn preview(&self) -> String {
        self.task.preview()
    }

    pub async fn run(self: Arc<Self>) -> Result<SystemManagerReloadResult, RemoteError> {
        let mut output = self.task.clone().run().await?;
        let sudo = explicit_refusal(&output)
            .then(|| self.session.upgrade())
            .flatten()
            .filter(|session| session.connected() && self.epoch == project_epoch())
            .map(|session| {
                Arc::new(SystemManagerReloadSudo {
                    session: Arc::downgrade(&session),
                    offer: Offer::new(self.epoch),
                })
            });
        if let Some(raw) = output.stdout.strip_prefix(GDBUS_ATTEMPT) {
            if output.exit_code == 0
                && (raw != "()\n" || !output.stderr.is_empty() || output.truncated)
            {
                return Err(RemoteError::Failed);
            }
            // The internal protocol is not presented as daemon output.
            output.stdout = if raw == "()\n" {
                String::new()
            } else {
                raw.to_owned()
            };
        }
        Ok(SystemManagerReloadResult { output, sudo })
    }
}

#[uniffi::export]
impl Session {
    pub fn prepare_system_manager_reload(
        self: Arc<Self>,
    ) -> Option<Arc<ReviewedSystemManagerReload>> {
        let epoch = project_epoch();
        let task = self.review_complete_stderr(NORMAL.into())?;
        (epoch == project_epoch()).then(|| {
            Arc::new(ReviewedSystemManagerReload {
                session: Arc::downgrade(&self),
                task,
                epoch,
            })
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn outcome(exit_code: u32, stdout: &str, stderr: &str, truncated: bool) -> TaskResult {
        TaskResult {
            exit_code,
            stdout: stdout.into(),
            stderr: stderr.into(),
            truncated,
        }
    }

    #[test]
    fn only_the_exact_direct_authorization_error_makes_a_sudo_offer() {
        assert!(explicit_refusal(&outcome(
            1,
            GDBUS_ATTEMPT,
            AUTH_REQUIRED,
            false
        )));
        for not_denied in [
            outcome(0, GDBUS_ATTEMPT, AUTH_REQUIRED, false),
            outcome(1, "", AUTH_REQUIRED, false),
            outcome(1, "systemd-reload/1 gdbus\n()\n", AUTH_REQUIRED, false),
            outcome(1, GDBUS_ATTEMPT, AUTH_REQUIRED, true),
            outcome(1, GDBUS_ATTEMPT, AUTH_REQUIRED.trim_end(), false),
            outcome(1, GDBUS_ATTEMPT, "Error: Timeout was reached\n", false),
            outcome(
                1,
                GDBUS_ATTEMPT,
                "Failed to reload daemon: Interactive authentication required.\n",
                false,
            ),
        ] {
            assert!(!explicit_refusal(&not_denied));
        }
    }

    #[test]
    fn sudo_offer_is_one_use_expires_and_can_be_retired() {
        fn fresh() -> Offer {
            Offer {
                created: Instant::now(),
                epoch: 22,
                consumed: AtomicBool::new(false),
            }
        }
        let once = fresh();
        assert!(!once.claim(21));
        assert!(once.claim(22));
        assert!(!once.claim(22));
        let stale = Offer {
            created: Instant::now() - Duration::from_secs(61),
            ..fresh()
        };
        assert!(!stale.claim(22));
        let retired = fresh();
        retired.retire();
        assert!(!retired.claim(22));
    }

    #[test]
    fn normal_and_reviewed_sudo_have_fixed_targets_without_credentials() {
        assert_eq!(
            NORMAL
                .matches("org.freedesktop.systemd1.Manager.Reload")
                .count(),
            1
        );
        assert!(!NORMAL.contains("sudo"));
        assert!(ELEVATED.ends_with("/usr/bin/sudo -n -- /usr/bin/systemctl --system --no-pager --no-ask-password daemon-reload"));
        for text in [NORMAL, ELEVATED] {
            for disallowed in [
                "--user",
                "--host",
                "--machine",
                "sudo -S",
                "sudo -A",
                "read ",
                " restart ",
                " stop ",
            ] {
                assert!(!text.contains(disallowed));
            }
        }
    }
}
