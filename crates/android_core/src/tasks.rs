//! The only native entry point for a reviewed SSH command. A preview holds
//! immutable input and a weak reference, never a reusable shell or identity.
pub(crate) mod console;
mod progress;
use crate::ssh::{
    RemoteError::{self, Failed, Offline, Permission, Trust},
    Session, scoped,
};
use russh::ChannelMsg;
use std::{
    sync::{
        Arc, Weak,
        atomic::{AtomicBool, Ordering},
    },
    time::{Duration, Instant},
};
use zeroize::Zeroizing;

const REVIEW_TTL: Duration = Duration::from_secs(120);
// Approval expiry and execution are separate budgets. Image builds and
// transfers often outlive short console commands, even with an active stream.
pub(crate) const COMMAND_TIMEOUT: Duration = Duration::from_secs(120);
pub(crate) const IMAGE_TIMEOUT: Duration = Duration::from_secs(30 * 60);
const STREAM_LIMIT: usize = 1024 * 1024;
const SCRIPT_LIMIT: usize = 32 * 1024;
const SSH_STDERR: u32 = 1;

#[derive(Clone, Copy)]
enum ExtendedDataPolicy {
    Legacy,
    StderrOnly,
    CompleteStderr,
}

impl ExtendedDataPolicy {
    fn accepts(self, kind: u32) -> bool {
        matches!(self, Self::Legacy) || kind == SSH_STDERR
    }
}

/// Completion evidence for actions which can produce a follow-up privilege review.
#[derive(Default)]
struct CompleteResponse {
    accepted: bool,
    eof: bool,
    closed: bool,
}

impl CompleteResponse {
    fn accept(&mut self) -> bool {
        !std::mem::replace(&mut self.accepted, true)
    }

    fn may_receive(&self) -> bool {
        self.accepted && !self.eof && !self.closed
    }

    fn end_output(&mut self) -> bool {
        if !self.may_receive() {
            return false;
        }
        self.eof = true;
        true
    }

    fn close(&mut self) {
        self.closed = true;
    }

    fn confirmed(&self, has_exit_status: bool) -> bool {
        self.accepted && self.eof && self.closed && has_exit_status
    }
}

#[derive(uniffi::Record)]
pub struct TaskResult {
    pub stdout: String,
    pub stderr: String,
    pub exit_code: u32,
    pub truncated: bool,
}

impl TaskResult {
    pub(crate) fn checked(self) -> Result<Self, RemoteError> {
        if self.exit_code != 0 {
            let text = self.stderr.to_ascii_lowercase();
            let permission = [
                "permission denied",
                "authentication required",
                "access denied",
                "not authorized",
            ]
            .iter()
            .any(|s| text.contains(s));
            return Err(if permission { Permission } else { Failed });
        }
        if self.truncated {
            return Err(Failed);
        }
        Ok(self)
    }
}

#[derive(Default)]
struct Capture {
    out: Vec<u8>,
    error: Vec<u8>,
    status: Option<u32>,
    truncated: bool,
}

impl Capture {
    fn append(&mut self, stderr: bool, data: &[u8]) {
        let buf = if stderr {
            &mut self.error
        } else {
            &mut self.out
        };
        let take = data.len().min(STREAM_LIMIT - buf.len());
        buf.extend_from_slice(&data[..take]);
        self.truncated |= take < data.len();
    }

    fn finish(self, reviewed: bool) -> Result<TaskResult, RemoteError> {
        // A reviewed task may print arbitrary binary. Structured queries
        // still reject malformed stdout instead of parsing replacement text.
        let lossy = |bytes| {
            String::from_utf8(bytes)
                .unwrap_or_else(|error| String::from_utf8_lossy(error.as_bytes()).into_owned())
        };
        Ok(TaskResult {
            exit_code: self.status.ok_or(Failed)?,
            stdout: if reviewed {
                lossy(self.out)
            } else {
                String::from_utf8(self.out).map_err(|_| Failed)?
            },
            stderr: lossy(self.error),
            truncated: self.truncated,
        })
    }
}

struct Approval {
    issued: Instant,
    projects: u64,
    used: AtomicBool,
}

impl Approval {
    fn expired(&self) -> bool {
        self.issued.elapsed() >= REVIEW_TTL || self.projects != crate::store::project_epoch()
    }

    fn claim(&self) -> Result<(), RemoteError> {
        if self.expired() || self.used.swap(true, Ordering::AcqRel) {
            return Err(Failed);
        }
        Ok(())
    }
}

#[derive(uniffi::Object)]
pub struct ReviewedTask {
    session: Weak<Session>,
    progress: Option<Arc<progress::Follow>>,
    timeout: Duration,
    extended_data: ExtendedDataPolicy,
    approval: Approval,
    route: String,
    command: String,
    source: Option<Zeroizing<String>>,
}

// POSIX quoting is applied exactly once, at russh's exec boundary, not to a
// user's script body. No Kotlin-provided field is interpolated as shell code.
pub(crate) fn literal(value: &str) -> String {
    format!("'{}'", value.replace('\'', "'\\''"))
}

pub(crate) fn hidden(c: char) -> bool {
    c.is_control()
        || matches!(c, '\u{061c}' | '\u{200b}'..='\u{200f}' | '\u{2028}'..='\u{202e}' | '\u{2066}'..='\u{2069}' | '\u{feff}')
}

pub(crate) fn valid_source(source: &str) -> bool {
    !source.trim().is_empty()
        && source.len() <= SCRIPT_LIMIT
        && !source
            .chars()
            .any(|c| hidden(c) && !matches!(c, '\n' | '\t'))
}

fn script_command(source: &str, directory: &str) -> Option<String> {
    interpreter(source, directory, "exec sh -s --")
}

fn interpreter(source: &str, directory: &str, shell: &'static str) -> Option<String> {
    if !valid_source(source) {
        return None;
    }
    if directory.is_empty() || directory == "." {
        return Some(shell.into());
    }
    if directory.len() > 4096
        || directory.contains(hidden)
        || directory.starts_with(['-', '~'])
        || directory.split('/').any(|component| component == "..")
    {
        return None;
    }
    let prefix = if directory.starts_with('/') {
        ""
    } else {
        "\"$HOME\"/"
    };
    Some(format!(
        "CDPATH= cd {prefix}{} && {shell}",
        literal(directory)
    ))
}

impl Session {
    pub(crate) fn review(
        self: &Arc<Self>,
        command: String,
        source: Option<String>,
    ) -> Option<Arc<ReviewedTask>> {
        self.review_inner(
            command,
            source,
            None,
            COMMAND_TIMEOUT,
            ExtendedDataPolicy::Legacy,
        )
    }

    pub(crate) fn review_complete_stderr(
        self: &Arc<Self>,
        command: String,
    ) -> Option<Arc<ReviewedTask>> {
        self.review_inner(
            command,
            None,
            None,
            COMMAND_TIMEOUT,
            ExtendedDataPolicy::CompleteStderr,
        )
    }

    pub(crate) fn review_docker(
        self: &Arc<Self>,
        command: String,
        source: Option<String>,
        timeout: Duration,
    ) -> Option<Arc<ReviewedTask>> {
        self.review_inner(
            command,
            source,
            Some(Arc::default()),
            timeout,
            ExtendedDataPolicy::Legacy,
        )
    }

    fn review_inner(
        self: &Arc<Self>,
        command: String,
        source: Option<String>,
        progress: Option<Arc<progress::Follow>>,
        timeout: Duration,
        extended_data: ExtendedDataPolicy,
    ) -> Option<Arc<ReviewedTask>> {
        if !self.connected() || self.route.lines().any(|s| s.contains(hidden)) {
            return None;
        }
        Some(Arc::new(ReviewedTask {
            session: Arc::downgrade(self),
            progress,
            timeout,
            extended_data,
            route: self.route.clone(),
            approval: Approval {
                issued: Instant::now(),
                projects: crate::store::project_epoch(),
                used: AtomicBool::new(false),
            },
            command,
            source: source.map(Zeroizing::new),
        }))
    }

    async fn capture(
        &self,
        command: &str,
        approval: Option<&ReviewedTask>,
    ) -> Result<TaskResult, RemoteError> {
        tokio::select! {
            biased;
            _ = self.until_retired() => Err(Offline),
            result = self.capture_active(command, approval) => result,
        }
    }

    async fn capture_active(
        &self,
        command: &str,
        approval: Option<&ReviewedTask>,
    ) -> Result<TaskResult, RemoteError> {
        let mut channel = self
            .handle
            .channel_open_session()
            .await
            .map_err(|_| Offline)?;
        // Check the active route and approval again after the async channel open.
        if !self.connected() {
            return Err(Trust);
        }
        if approval.is_some_and(|task| task.approval.expired()) {
            return Err(Failed);
        }
        channel
            .exec(true, command.as_bytes())
            .await
            .map_err(|_| Failed)?;
        if let Some(source) = approval.and_then(|task| task.source.as_ref()) {
            if !self.connected() || approval.is_some_and(|task| task.approval.expired()) {
                return Err(Trust);
            }
            channel.data(source.as_bytes()).await.map_err(|_| Failed)?;
        }
        channel.eof().await.map_err(|_| Failed)?;
        let mut captured = Capture::default();
        let strict = approval.is_some_and(|ticket| {
            matches!(ticket.extended_data, ExtendedDataPolicy::CompleteStderr)
        });
        let mut proof = strict.then(CompleteResponse::default);
        let progress = approval.and_then(|ticket| ticket.progress.as_ref());
        while let Some(msg) = channel.wait().await {
            match msg {
                ChannelMsg::Data { data } => {
                    if proof.as_ref().is_some_and(|p| !p.may_receive()) {
                        return Err(Failed);
                    }
                    captured.append(false, &data);
                    if let Some(follow) = progress {
                        follow.append(false, &data);
                    }
                }
                ChannelMsg::ExtendedData { ext, data } => {
                    if proof
                        .as_ref()
                        .is_some_and(|p| !p.may_receive() || ext != SSH_STDERR)
                    {
                        return Err(Failed);
                    }
                    // The Console exposes actual stderr, not unassigned extension data.
                    if approval.is_some_and(|task| !task.extended_data.accepts(ext)) {
                        continue;
                    }
                    captured.append(true, &data);
                    if let Some(follow) = progress {
                        follow.append(true, &data);
                    }
                }
                ChannelMsg::ExitStatus { exit_status } => {
                    if proof.as_ref().is_some_and(|p| !p.accepted)
                        || captured.status.replace(exit_status).is_some()
                    {
                        return Err(Failed);
                    }
                }
                ChannelMsg::Failure | ChannelMsg::ExitSignal { .. } => return Err(Failed),
                ChannelMsg::Success => {
                    if proof.as_mut().is_some_and(|p| !p.accept()) {
                        return Err(Failed);
                    }
                }
                ChannelMsg::Eof => {
                    if proof.as_mut().is_some_and(|p| !p.end_output()) {
                        return Err(Failed);
                    }
                }
                ChannelMsg::Close => {
                    if let Some(p) = proof.as_mut() {
                        p.close();
                    }
                    break;
                }
                _ => {}
            }
            if approval.is_none() && captured.truncated {
                return Err(Failed);
            }
        }
        if proof
            .as_ref()
            .is_some_and(|p| !p.confirmed(captured.status.is_some()) || !self.connected())
        {
            return Err(Failed);
        }
        captured.finish(approval.is_some())
    }

    pub(crate) async fn exec(
        self: Arc<Self>,
        command: impl Into<String>,
    ) -> Result<String, RemoteError> {
        Ok(self.read_streams(command.into()).await?.stdout)
    }

    pub(crate) async fn read_streams(
        self: Arc<Self>,
        command: String,
    ) -> Result<TaskResult, RemoteError> {
        self.read_streams_status(command).await?.checked()
    }

    pub(crate) async fn read_streams_status(
        self: Arc<Self>,
        command: String,
    ) -> Result<TaskResult, RemoteError> {
        self.read_streams_with_deadline(command, Duration::from_secs(10), Offline)
            .await
    }

    pub(crate) async fn read_streams_with_deadline(
        self: Arc<Self>,
        command: String,
        deadline: Duration,
        timeout_error: RemoteError,
    ) -> Result<TaskResult, RemoteError> {
        scoped(async move {
            tokio::time::timeout(deadline, self.capture(&command, None))
                .await
                .map_err(|_| timeout_error)?
        })
        .await
        .map_err(|_| Offline)?
    }
}

#[uniffi::export]
impl Session {
    pub fn prepare_python_at(
        self: Arc<Self>,
        source: String,
        directory: String,
    ) -> Option<Arc<ReviewedTask>> {
        let command = interpreter(&source, &directory, "exec python3 -")?;
        self.review(command, Some(source))
    }

    pub fn prepare_script(self: Arc<Self>, source: String) -> Option<Arc<ReviewedTask>> {
        self.prepare_script_at(source, String::new())
    }

    pub fn prepare_script_at(
        self: Arc<Self>,
        source: String,
        directory: String,
    ) -> Option<Arc<ReviewedTask>> {
        let command = script_command(&source, &directory)?;
        self.review(command, Some(source))
    }
}

#[uniffi::export]
impl ReviewedTask {
    pub fn preview(&self) -> String {
        let mut text = format!("{}\n\n{}", self.route, self.command);
        if let Some(source) = &self.source {
            text.push_str("\n\nstdin:\n");
            text.push_str(source);
        }
        text
    }

    pub async fn run(self: Arc<Self>) -> Result<TaskResult, RemoteError> {
        self.approval.claim()?;
        let _progress = self.progress.as_ref().and_then(|follow| follow.start());
        let session = self.session.upgrade().ok_or(Offline)?;
        scoped(async move {
            tokio::time::timeout(self.timeout, session.capture(&self.command, Some(&self)))
                .await
                .map_err(|_| Offline)?
        })
        .await
        .map_err(|_| Offline)?
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn privilege_follow_up_needs_normal_ssh_accept_eof_exit_and_close() {
        let mut p = CompleteResponse::default();
        assert!(!p.may_receive());
        assert!(!p.end_output());
        assert!(p.accept());
        assert!(!p.accept());
        assert!(p.may_receive());
        assert!(!p.confirmed(true));
        assert!(p.end_output());
        assert!(!p.end_output());
        assert!(!p.may_receive());
        assert!(!p.confirmed(true));
        p.close();
        assert!(!p.confirmed(false));
        assert!(p.confirmed(true));
        let mut missing_eof = CompleteResponse::default();
        assert!(missing_eof.accept());
        missing_eof.close();
        assert!(!missing_eof.confirmed(true));
    }

    #[test]
    fn commands_and_directory_cannot_rewrite_each_other() {
        let source = "printf '%s' \"$HOME\"\n";
        assert_eq!(script_command(source, "").as_deref(), Some("exec sh -s --"));
        assert_eq!(
            interpreter("print('hello')", "/srv/docs", "exec python3 -").unwrap(),
            "CDPATH= cd '/srv/docs' && exec python3 -"
        );
        assert_eq!(
            script_command(source, "Bo's demo/$(date)").unwrap(),
            "CDPATH= cd \"$HOME\"/'Bo'\\''s demo/$(date)' && exec sh -s --"
        );
        assert_eq!(
            script_command(source, "/srv/a b").unwrap(),
            "CDPATH= cd '/srv/a b' && exec sh -s --"
        );
        for dir in ["-P", "../x", "~/demo", "x/../demo", "x\ny", "x\u{202e}"] {
            assert!(script_command(source, dir).is_none());
        }
        for body in [
            "",
            "\t \n",
            "a\0b",
            "abc\u{202e}",
            &"x".repeat(SCRIPT_LIMIT + 1),
        ] {
            assert!(script_command(body, "").is_none());
        }
    }

    #[test]
    fn preview_is_immutable_and_cannot_be_replayed_or_outlive_session() {
        let task = Arc::new(ReviewedTask {
            approval: Approval {
                issued: Instant::now(),
                projects: crate::store::project_epoch(),
                used: AtomicBool::new(false),
            },
            route: "fixture".into(),
            session: Weak::new(),
            progress: None,
            timeout: COMMAND_TIMEOUT,
            extended_data: ExtendedDataPolicy::Legacy,
            command: "exec sh -s --".into(),
            source: Some(Zeroizing::new("printf hello".into())),
        });
        assert!(!task.enable_docker_progress());
        assert!(task.docker_progress(0).is_none());
        assert_eq!(
            task.preview(),
            "fixture\n\nexec sh -s --\n\nstdin:\nprintf hello"
        );
        assert!(matches!(
            crate::RUNTIME.block_on(task.clone().run()),
            Err(Offline)
        ));
        assert!(matches!(crate::RUNTIME.block_on(task.run()), Err(Failed)));
        let expired = Approval {
            issued: Instant::now() - REVIEW_TTL,
            projects: crate::store::project_epoch(),
            used: AtomicBool::new(false),
        };
        assert!(expired.claim().is_err());
    }

    #[test]
    fn binary_is_lossy_only_for_display_and_never_parsed_as_a_valid_response() {
        let capture = || Capture {
            status: Some(0),
            out: vec![0xff, b'o', b'k'],
            error: vec![0xff],
            ..Default::default()
        };
        assert!(capture().finish(false).is_err());
        let shown = capture().finish(true).unwrap();
        assert_eq!(shown.stdout, "�ok");
        assert_eq!(shown.stderr, "�");
    }

    #[test]
    fn require_exit_and_bound_both_streams() {
        assert!(Capture::default().finish(false).is_err());
        let mut result = Capture {
            status: Some(1),
            ..Default::default()
        };
        result.append(true, b"permission ");
        result.append(true, b"denied");
        assert!(matches!(
            result.finish(false).unwrap().checked(),
            Err(Permission)
        ));
        let mut result = Capture {
            status: Some(0),
            ..Default::default()
        };
        for stderr in [true, false] {
            result.append(stderr, &vec![b'a'; STREAM_LIMIT]);
            result.append(stderr, &[0xff; 32]);
        }
        let output = result.finish(true).unwrap();
        assert_eq!(output.stdout.len(), STREAM_LIMIT);
        assert_eq!(output.stderr.len(), STREAM_LIMIT);
        assert!(output.truncated);
        assert!(output.checked().is_err());
    }
}
