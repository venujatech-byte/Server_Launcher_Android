//! Passive output for one explicitly admitted Console command. Its approved
//! source still owns stdin through EOF; this is not a second shell or an input channel.
use super::{
    COMMAND_TIMEOUT, ExtendedDataPolicy, ReviewedTask, TaskResult,
    interpreter as interpreter_command, progress, script_command,
};
use crate::ssh::{RemoteError, Session};
use std::sync::{
    Arc,
    atomic::{AtomicBool, Ordering},
};

#[derive(Clone, Copy, uniffi::Enum)]
pub enum ConsoleInterpreter {
    Shell,
    Python,
}

#[derive(uniffi::Record)]
pub struct ConsoleCommandProgress {
    pub revision: u64,
    pub stdout: String,
    pub stderr: String,
    pub truncated: bool,
}

#[derive(uniffi::Object)]
pub struct PreparedConsoleCommand {
    task: Arc<ReviewedTask>,
    tail: Arc<progress::Follow>,
    retired: AtomicBool,
}

#[uniffi::export]
impl Session {
    /// This only constructs the exact preview and arms an empty observer.
    pub fn prepare_console_command(
        self: Arc<Self>,
        interpreter: ConsoleInterpreter,
        source: String,
        directory: String,
    ) -> Option<Arc<PreparedConsoleCommand>> {
        let command = match interpreter {
            ConsoleInterpreter::Shell => script_command(&source, &directory),
            ConsoleInterpreter::Python => {
                interpreter_command(&source, &directory, "exec python3 -")
            }
        }?;
        let tail = Arc::<progress::Follow>::default();
        let task = self.review_inner(
            command,
            Some(source),
            Some(tail.clone()),
            COMMAND_TIMEOUT,
            ExtendedDataPolicy::StderrOnly,
        )?;
        if !tail.arm(&task.approval.used) {
            return None;
        }
        Some(Arc::new(PreparedConsoleCommand {
            task,
            tail,
            retired: AtomicBool::new(false),
        }))
    }
}

#[uniffi::export]
impl PreparedConsoleCommand {
    pub fn preview(&self) -> String {
        self.task.preview()
    }

    /// Snapshots replace one another. Only run_once supplies the real exit result.
    pub fn progress(&self, after_revision: u64) -> Option<ConsoleCommandProgress> {
        let owner = self.task.session.upgrade()?;
        let current = || !self.retired.load(Ordering::Acquire) && owner.connected();
        if !current() {
            return None;
        }
        let snapshot = self.tail.poll(after_revision)?;
        current().then_some(ConsoleCommandProgress {
            revision: snapshot.revision,
            stdout: snapshot.stdout,
            stderr: snapshot.stderr,
            truncated: snapshot.truncated,
        })
    }

    /// Invoked exactly once by the focused foreground review, not by a reader.
    pub async fn run_once(self: Arc<Self>) -> Result<TaskResult, RemoteError> {
        self.task.clone().run().await
    }

    /// Refuse a not-yet-claimed Run and immediately stop following output.
    /// A command already admitted may finish on the host; this is not a kill.
    pub fn retire(&self) {
        self.task.approval.used.store(true, Ordering::Release);
        self.retired.store(true, Ordering::Release);
        self.tail.retire();
    }
}

impl Drop for PreparedConsoleCommand {
    fn drop(&mut self) {
        self.retire();
    }
}
