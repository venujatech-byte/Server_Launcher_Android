//! Bounded, credential-free system journal snapshots for the two XRDP units.
use crate::{
    ssh::{RemoteError, Session},
    tasks::TaskResult,
};
use std::sync::Arc;

// Matches the existing systemd journal's entry cap and short-iso renderer.
const PREFIX: &str = "LC_ALL=C SYSTEMD_COLORS=0 SYSTEMD_URLIFY=0 /usr/bin/journalctl --system --no-pager --utc --lines=300 --output=short-iso --unit=";
const MAX_BYTES: usize = 100_000;

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum XrdpJournalUnit {
    Xrdp,
    Sesman,
}

impl XrdpJournalUnit {
    fn command(self) -> String {
        let unit = match self {
            Self::Xrdp => "xrdp.service",
            Self::Sesman => "xrdp-sesman.service",
        };
        format!("{PREFIX}{unit}")
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum XrdpJournalState {
    Entries,
    Empty,
    AccessLimited,
    Unavailable,
}

#[derive(Debug, PartialEq, Eq, uniffi::Record)]
pub struct XrdpJournalSnapshot {
    pub state: XrdpJournalState,
    pub content: String,
}

fn classify(result: TaskResult) -> XrdpJournalSnapshot {
    use XrdpJournalState::*;
    let state = if result.truncated || result.stderr.len() > 4096 {
        Unavailable
    } else if result.stderr.lines().any(|line| {
        let line = line.trim().to_ascii_lowercase();
        line.contains("insufficient permissions")
            || line.ends_with(": permission denied")
            || line.starts_with("hint: you are currently not seeing messages from ")
    }) {
        // Some journalctl versions emit a privilege hint even on exit 0.
        // Do not label a partial or inaccessible result "no entries".
        AccessLimited
    } else if result.exit_code != 0
        || !result.stderr.is_empty()
        || result.stdout.len() > MAX_BYTES
        || (!result.stdout.is_empty() && !result.stdout.ends_with('\n'))
    {
        Unavailable
    } else if matches!(result.stdout.trim(), "" | "-- No entries --") {
        Empty
    } else {
        Entries
    };
    XrdpJournalSnapshot {
        state,
        content: if state == Entries {
            result.stdout
        } else {
            String::new()
        },
    }
}

#[uniffi::export]
impl Session {
    pub async fn xrdp_journal(
        self: Arc<Self>,
        unit: XrdpJournalUnit,
    ) -> Result<XrdpJournalSnapshot, RemoteError> {
        let output = self.clone().read_streams_status(unit.command()).await?;
        if !self.connected() {
            return Err(RemoteError::Offline);
        }
        Ok(classify(output))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exactly_one_system_unit_without_following_or_hiding_access_warnings() {
        for (unit, name) in [
            (XrdpJournalUnit::Xrdp, "xrdp.service"),
            (XrdpJournalUnit::Sesman, "xrdp-sesman.service"),
        ] {
            let command = unit.command();
            assert!(command.ends_with(&format!("--unit={name}")));
            assert_eq!(command.matches("--unit=").count(), 1);
            assert!(command.contains("/usr/bin/journalctl --system --no-pager --utc --lines=300"));
            for denied in [
                "--user",
                "--follow",
                "--quiet",
                " -q",
                "sudo ",
                "--file",
                "--directory",
            ] {
                assert!(!command.contains(denied));
            }
        }
    }

    #[test]
    fn limited_access_is_not_redisplayed_as_an_empty_or_partial_journal() {
        use XrdpJournalState::*;
        let output = |stdout: &str, stderr: &str, exit_code, truncated| {
            classify(TaskResult {
                stdout: stdout.into(),
                stderr: stderr.into(),
                exit_code,
                truncated,
            })
        };
        let body = "2026-12-19T20:06:11+0000 fixture xrdp[12]: sample\n";
        assert_eq!(output(body, "", 0, false).content, body);
        assert_eq!(output("-- No entries --\n", "", 0, false).state, Empty);
        assert_eq!(output("", "", 0, false).state, Empty);
        assert_eq!(output("incomplete", "", 0, false).state, Unavailable);
        for (stderr, code) in [
            (
                "Hint: You are currently not seeing messages from the system.\n",
                0,
            ),
            (
                "Warning: Some journal files were not opened due to insufficient permissions.\n",
                0,
            ),
            (
                "No journal files were opened due to insufficient permissions.\n",
                1,
            ),
            ("Failed to open journal: Permission denied\n", 1),
        ] {
            let observed = output(body, stderr, code, false);
            assert_eq!(observed.state, AccessLimited);
            assert!(observed.content.is_empty());
        }
        assert_eq!(
            output("", "No journal files were found.\n", 1, false).state,
            Unavailable
        );
        assert_eq!(
            output(body, "Unknown warning\n", 0, false).state,
            Unavailable
        );
        assert_eq!(output(body, "", 0, true).state, Unavailable);
        assert_eq!(
            output(&"a".repeat(MAX_BYTES + 1), "", 0, false).state,
            Unavailable
        );
        assert_eq!(
            output("insufficient permissions\n", "", 0, false).state,
            Entries
        );
    }
}
