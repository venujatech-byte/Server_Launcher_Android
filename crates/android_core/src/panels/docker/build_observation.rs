//! Read-only reconciliation for a reviewed image build with an unknown result.
//! An existing tag is current image state, not proof of which build created it.
use super::{ENGINE, image_id, literal, plans::tagged};
use crate::{
    ssh::{RemoteError, RemoteError::Failed, Session},
    tasks::TaskResult,
};
use std::sync::Arc;

fn query(tag: &str) -> Option<String> {
    tagged(tag).then(|| {
        format!(
            "{ENGINE} image inspect --format '{{{{json .Id}}}}' -- {}",
            literal(tag)
        )
    })
}

fn current_id(receipt: &TaskResult) -> Option<String> {
    if receipt.exit_code != 0 || receipt.truncated || !receipt.stderr.is_empty() {
        return None;
    }
    // Docker emits exactly one JSON string and a newline for a single match.
    // Never display arbitrary output, multiple records or an abbreviated ID.
    let id = receipt.stdout.strip_prefix('"')?.strip_suffix("\"\n")?;
    image_id(id).then(|| id.to_owned())
}

#[uniffi::export]
impl Session {
    pub async fn check_docker_build_image(
        self: Arc<Self>,
        tag: String,
    ) -> Result<String, RemoteError> {
        let command = query(&tag).ok_or(Failed)?;
        if !self.connected() {
            return Err(Failed);
        }
        // This is the same non-elevated socket and environment as the original
        // Build plan, not the remembered sudo mode for separate Docker reads.
        let receipt = self.clone().read_streams_status(command).await?;
        if !self.connected() {
            return Err(Failed);
        }
        current_id(&receipt).ok_or(Failed)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_only_one_explicit_tag_from_the_builds_socket() {
        let command = query("registry.example:5000/demo/app:release").unwrap();
        assert_eq!(
            command.strip_prefix(ENGINE),
            Some(
                " image inspect --format '{{json .Id}}' -- 'registry.example:5000/demo/app:release'"
            )
        );
        assert!(command.contains("--host unix:///var/run/docker.sock"));
        assert!(!command.contains("sudo"));
        for tag in [
            "ubuntu",
            "ubuntu:",
            "-n:latest",
            "app:next --force",
            "reg:1/a:v;false",
            "reg:1/a:v\nid",
        ] {
            assert!(query(tag).is_none(), "{tag}");
        }
        assert!(query(&format!("app@sha256:{}", "a".repeat(64))).is_none());
    }

    #[test]
    fn accepts_one_full_id_only_with_clean_success_and_no_truncation() {
        let id = format!("sha256:{}", "d".repeat(64));
        let mut result = TaskResult {
            stdout: format!("\"{id}\"\n"),
            stderr: String::new(),
            exit_code: 0,
            truncated: false,
        };
        assert_eq!(current_id(&result).as_deref(), Some(id.as_str()));
        result.exit_code = 1;
        assert_eq!(current_id(&result), None);
        result.exit_code = 0;
        result.truncated = true;
        assert_eq!(current_id(&result), None);
        result.truncated = false;
        result.stderr = "private diagnostic".into();
        assert_eq!(current_id(&result), None);
        result.stderr.clear();
        for output in [
            format!("\"{id}\"\n\"{id}\"\n"),
            format!("\"{id}\""),
            format!("{id}\n"),
            "\"sha256:abcd\"\n".into(),
            format!("\"sha256:{}\"\n", "G".repeat(64)),
            format!(" \"{id}\"\n"),
        ] {
            result.stdout = output;
            assert_eq!(current_id(&result), None);
        }
    }
}
