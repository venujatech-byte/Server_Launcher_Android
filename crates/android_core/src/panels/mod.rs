//! Read-only panels execute only native, closed-set queries on an active SSH
//! workspace. A phone or PRoot runtime is never treated as a Docker host.
mod cpu_execution;
mod docker;
mod machine;
mod process_io;
mod rates;
mod readings;

use crate::ssh::{RemoteError, Session};
use std::sync::Arc;

#[derive(Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum RemotePanel {
    Engine,
    Containers,
    Images,
    Volumes,
    Networks,
    Compose,
    DiskUsage,
    ContainerLogs,
    ContainerStats,
    ContainerDetail,
    ImageHistory,
    Processes,
    ProcessDetail,
    Storage,
    Memory,
    NetworkIo,
    Temperatures,
    Cpu,
    Battery,
    Journal,
    WholeDisks,
}

#[derive(Debug, uniffi::Record)]
pub struct PanelRow {
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub detail: String,
    pub state: String,
}

// A bounded byte stream can still contain hundreds of thousands of tiny
// records. Reject the entire list before materializing native and JVM rows.
pub(crate) const MAX_ROWS: usize = 16_384;

pub(crate) fn bounded_lines(text: &str, limit: usize) -> Result<std::str::Lines<'_>, RemoteError> {
    let lines = text.lines();
    if lines.clone().nth(limit).is_some() {
        return Err(RemoteError::Failed);
    }
    Ok(lines)
}

fn visible(text: String) -> String {
    let hidden = |c: char| {
        (c.is_control() && !matches!(c, '\n' | '\t'))
            || matches!(c, '\u{061c}' | '\u{200e}' | '\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}')
    };
    if text.chars().any(hidden) {
        text.replace(hidden, "�")
    } else {
        text
    }
}

#[test]
fn normal_panel_text_is_reused_but_controls_and_bidi_are_still_hidden() {
    let clean = "CPU · 42 °C\ncurrent\t↑".to_owned();
    let pointer = clean.as_ptr();
    let result = visible(clean);
    assert_eq!(result.as_ptr(), pointer);
    assert_eq!(visible("A\0\u{202e}\u{2068}B\tC".into()), "A���B\tC");
}

fn row(
    id: impl Into<String>,
    title: impl Into<String>,
    subtitle: impl Into<String>,
    detail: impl Into<String>,
    state: impl Into<String>,
) -> PanelRow {
    PanelRow {
        id: id.into(),
        title: visible(title.into()),
        subtitle: visible(subtitle.into()),
        detail: visible(detail.into()),
        state: visible(state.into()),
    }
}

#[uniffi::export]
impl Session {
    pub async fn panel(
        self: Arc<Self>,
        panel: RemotePanel,
        target: String,
    ) -> Result<Vec<PanelRow>, RemoteError> {
        if let Some(query) = docker::query(panel, &target)? {
            if panel == RemotePanel::ContainerStats {
                let data = docker::read_access(self.clone(), query, true).await?;
                let rows = docker::parse_stats(&target, data)?;
                if !self.connected() {
                    return Err(RemoteError::Offline);
                }
                return Ok(rows);
            }
            let data = docker::read_access(self, query, panel != RemotePanel::Compose).await?;
            return docker::parse(panel, &data.stdout, &data.stderr);
        }
        let command = machine::query(panel, &target).ok_or(RemoteError::Failed)?;
        let text = self.exec(command).await?;
        machine::parse(panel, &text)
    }
}
