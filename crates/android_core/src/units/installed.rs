//! Installed service files are not the same as loaded or running services.
use super::{MAX_ROWS, RemoteError, Session, bounded_lines, systemctl, valid_unit};
use std::sync::Arc;

#[derive(uniffi::Record)]
pub struct InstalledUnit {
    pub name: String,
    pub state: String,
    pub preset: Option<String>,
}

fn listing(user: bool) -> String {
    format!(
        "env LC_ALL=C SYSTEMD_COLORS=0 SYSTEMD_URLIFY=0 {} list-unit-files --type=service --plain --full --no-legend",
        systemctl(user)
    )
}

fn state_token(value: &str) -> bool {
    (1..=32).contains(&value.len())
        && value.starts_with(|c: char| c.is_ascii_lowercase())
        && value.bytes().all(|b| b.is_ascii_lowercase() || b == b'-')
}

fn parse_files(text: &str) -> Result<Vec<InstalledUnit>, RemoteError> {
    let mut files = Vec::new();
    for line in bounded_lines(text, MAX_ROWS)? {
        if line.len() > 512 || line.bytes().any(|b| b.is_ascii_control() && b != b'\t') {
            return Err(RemoteError::Failed);
        }
        let mut fields = line.split_ascii_whitespace();
        let Some(name) = fields.next() else { continue };
        let state = fields.next().ok_or(RemoteError::Failed)?;
        let preset = fields.next().filter(|v| *v != "-");
        if !valid_unit(name)
            || !state_token(state)
            || preset.is_some_and(|p| !state_token(p))
            || fields.next().is_some()
        {
            return Err(RemoteError::Failed);
        }
        files.push(InstalledUnit {
            name: name.into(),
            state: state.into(),
            preset: preset.map(String::from),
        });
    }
    Ok(files)
}

#[uniffi::export]
impl Session {
    pub async fn installed_units(
        self: Arc<Self>,
        user: bool,
    ) -> Result<Vec<InstalledUnit>, RemoteError> {
        parse_files(&self.exec(listing(user)).await?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn installed_states_are_distinct_from_running_status() {
        let rows = parse_files(
            "docs.service disabled enabled\nworker@.service static -\njob.service masked-runtime\n",
        )
        .unwrap();
        assert_eq!(rows.len(), 3);
        assert_eq!(rows[0].state, "disabled");
        assert_eq!(rows[0].preset.as_deref(), Some("enabled"));
        assert_eq!(rows[1].name, "worker@.service");
        assert!(rows[1].preset.is_none());
        assert!(rows[2].preset.is_none());
        assert!(parse_files("").unwrap().is_empty());
        assert!(listing(true).contains("--user"));
        assert!(listing(false).contains("--system"));
        assert!(listing(false).contains(" list-unit-files --type=service "));
        assert!(listing(false).contains("--no-ask-password"));
    }

    #[test]
    fn malformed_or_oversized_lists_are_not_partially_trusted() {
        for row in [
            "other.socket enabled",
            "demo.service",
            "demo.service enabled bad extra",
            "--demo.service enabled",
            "demo.service disabled\u{202e}",
            "demo.service disabled <invalid>",
        ] {
            assert!(parse_files(&format!("ok.service static -\n{row}")).is_err());
        }
        assert!(parse_files(&"a.service static\n".repeat(MAX_ROWS + 1)).is_err());
    }
}
