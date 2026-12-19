//! Read a sealed snapshot of fixed text inputs inside the explicitly selected SSH build folder.
use crate::{
    ssh::{RemoteError, RemoteError::Failed, Session},
    store::{self, SavedServer},
    tasks::literal,
    termux::project_path,
};
use serde::Deserialize;
use std::sync::Arc;

const READER: &str = include_str!("build_inputs.py");
const MAX_FILE: usize = 16 * 1024;
const MAX_REPLY: usize = 320 * 1024;
const MAX_NAMES: usize = 48;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Deserialize, uniffi::Enum)]
#[serde(rename_all = "snake_case")]
pub enum DockerBuildInputState {
    Readable,
    Missing,
    Unavailable,
}

#[derive(Deserialize, uniffi::Record)]
#[serde(deny_unknown_fields)]
pub struct DockerBuildInput {
    pub state: DockerBuildInputState,
    pub text: Option<String>,
}

#[derive(Deserialize, uniffi::Record)]
#[serde(deny_unknown_fields)]
pub struct DockerBuildInputs {
    pub dockerfile: DockerBuildInput,
    pub dockerignore: DockerBuildInput,
    pub dockerfile_ignore: DockerBuildInput,
    pub top_names: Vec<String>,
    pub partial: bool,
}

fn command(relative: &str) -> Option<String> {
    project_path(relative).then(|| {
        format!(
            "exec /usr/bin/python3 -I -S -c {} {}",
            literal(READER),
            literal(relative)
        )
    })
}

fn parse(text: &str) -> Result<DockerBuildInputs, RemoteError> {
    if text.len() > MAX_REPLY {
        return Err(Failed);
    }
    let snapshot: DockerBuildInputs = serde_json::from_str(text).map_err(|_| Failed)?;
    for file in [
        &snapshot.dockerfile,
        &snapshot.dockerignore,
        &snapshot.dockerfile_ignore,
    ] {
        match (file.state, file.text.as_deref()) {
            (DockerBuildInputState::Readable, Some(body)) if body.len() <= MAX_FILE => {}
            (DockerBuildInputState::Missing | DockerBuildInputState::Unavailable, None) => {}
            _ => return Err(Failed),
        }
    }
    if snapshot.top_names.len() > MAX_NAMES
        || snapshot.top_names.windows(2).any(|pair| pair[0] >= pair[1])
        || snapshot.top_names.iter().any(|name| {
            name.len() > 96
                || !name
                    .as_bytes()
                    .first()
                    .is_some_and(u8::is_ascii_alphanumeric)
                || !name
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b"_.-".contains(&b))
        })
    {
        return Err(Failed);
    }
    Ok(snapshot)
}

#[uniffi::export]
impl Session {
    /// Inspect fixed build files under the explicitly selected SSH home-relative draft.
    /// This neither approves a Build nor runs Docker.
    pub async fn preview_draft_docker_inputs(
        self: Arc<Self>,
        folder: String,
    ) -> Result<DockerBuildInputs, RemoteError> {
        let command = command(&folder).ok_or(Failed)?;
        if !self.connected() {
            return Err(Failed);
        }
        let output = self.clone().exec(command).await?;
        if !self.connected() {
            return Err(Failed);
        }
        parse(&output)
    }

    pub async fn preview_saved_docker_inputs(
        self: Arc<Self>,
        project: SavedServer,
    ) -> Result<DockerBuildInputs, RemoteError> {
        let epoch = store::project_epoch();
        let command = command(&project.cwd).ok_or(Failed)?;
        let project_id = store::saved_project(&self.workspace, &project).ok_or(Failed)?;
        if !self.connected() || store::project_epoch() != epoch {
            return Err(Failed);
        }
        let output = self.clone().exec(command).await?;
        if !self.connected()
            || store::project_epoch() != epoch
            || store::saved_project(&self.workspace, &project).as_ref() != Some(&project_id)
        {
            return Err(Failed);
        }
        parse(&output)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    const GOOD: &str = r#"{"dockerfile":{"state":"readable","text":"FROM scratch\n"},"dockerignore":{"state":"missing","text":null},"dockerfile_ignore":{"state":"readable","text":""},"top_names":["Dockerfile","src"],"partial":true}"#;

    #[test]
    fn native_command_cannot_select_arbitrary_files_or_escape_the_saved_folder() {
        assert!(
            command("projects/web")
                .unwrap()
                .ends_with(" 'projects/web'")
        );
        for path in [
            "", ".", "..", "/tmp/app", "app/..", "app/./x", "app//src", "-x", "app; id", "app\nls",
        ] {
            assert!(command(path).is_none(), "{path:?}");
        }
    }

    #[test]
    fn validates_reply_and_an_empty_read_is_distinct_from_missing() {
        let observed = parse(GOOD).unwrap();
        assert_eq!(observed.dockerfile.text.as_deref(), Some("FROM scratch\n"));
        assert_eq!(observed.dockerignore.state, DockerBuildInputState::Missing);
        assert_eq!(observed.dockerfile_ignore.text.as_deref(), Some(""));
        assert!(observed.partial);
        assert_eq!(observed.top_names, ["Dockerfile", "src"]);
        for changed in [
            GOOD.replace(
                "\"missing\",\"text\":null",
                "\"missing\",\"text\":\"forged\"",
            ),
            GOOD.replace("\"src\"", "\"Dockerfile\""),
            GOOD.replace("\"src\"", "\"src/payload\""),
            GOOD.replace("\"src\"", "\".hidden\""),
            GOOD.replace(
                "\"FROM scratch\\n\"",
                &format!("\"{}\"", "a".repeat(MAX_FILE + 1)),
            ),
            format!("{GOOD}{}", " ".repeat(MAX_REPLY)),
        ] {
            assert!(parse(&changed).is_err());
        }
    }
}
