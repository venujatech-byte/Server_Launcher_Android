mod attachments;
mod compose_state;
mod image_metadata;

use super::{
    ENGINE, PanelRow, full_id, image_id, literal, plans, reference, row, scalar, template,
};
use crate::panels::{MAX_ROWS, bounded_lines};
use crate::ssh::{
    RemoteError::{self, Failed},
    Session,
};
use crate::tasks::TaskResult;
use serde_json::Value;
use std::sync::Arc;

#[derive(Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum DockerView {
    ImageInfo,
    ImageLayers,
    VolumeInfo,
    NetworkInfo,
    ComposeServices,
    ComposeImages,
    ComposeVolumes,
    NetworkAttachments,
    ComposeProjectContainers,
    ImageMetadata,
}
use DockerView::*;

fn properties(view: DockerView) -> &'static [&'static str] {
    match view {
        ImageInfo => &["Id", "Created", "Os", "Architecture", "Size", "RootFS.Type"],
        NetworkInfo => &[
            "Id",
            "Name",
            "Driver",
            "Scope",
            "Created",
            "Internal",
            "Attachable",
            "Ingress",
            "EnableIPv6",
        ],
        VolumeInfo => &["Name", "Driver", "Scope", "CreatedAt", "Mountpoint"],
        _ => &[],
    }
}

fn query(view: DockerView, target: &str, project: &str) -> Option<String> {
    if view == ComposeProjectContainers {
        return if project.is_empty() {
            compose_state::query(target)
        } else {
            None
        };
    }
    // The Compose CLI can load includes from the selected file. These queries
    // are for an explicit user-selected, trusted file only, never auto-discovery.
    let config = match view {
        ComposeServices => Some("config --no-interpolate --no-env-resolution --services"),
        ComposeImages => Some("config --no-interpolate --no-env-resolution --images"),
        ComposeVolumes => Some("config --no-interpolate --no-env-resolution --volumes"),
        _ => None,
    };
    if let Some(config) = config {
        return plans::compose_command(target, project, config);
    }
    if !project.is_empty() {
        return None;
    }
    let kind = match view {
        ImageInfo | ImageLayers | ImageMetadata if image_id(target) => "image",
        NetworkInfo | NetworkAttachments if full_id(target) => "network",
        VolumeInfo if plans::resource(target) => "volume",
        _ => return None,
    };
    let format = match view {
        ImageMetadata => literal(image_metadata::FORMAT),
        ImageLayers => "'{{json .RootFS.Layers}}'".to_owned(),
        NetworkAttachments => literal(&attachments::projection(target)),
        _ => template(properties(view)),
    };
    Some(format!(
        "{ENGINE} {kind} inspect --format {format} -- {}",
        literal(target)
    ))
}

fn parse(view: DockerView, target: &str, output: &str) -> Result<Vec<PanelRow>, RemoteError> {
    if view == NetworkAttachments {
        return attachments::parse(target, output);
    }
    if view == ImageLayers {
        let layers: Option<Vec<String>> = serde_json::from_str(output).map_err(|_| Failed)?;
        return layers
            .unwrap_or_default()
            .into_iter()
            .enumerate()
            .map(|(i, id)| {
                if !image_id(&id) {
                    return Err(Failed);
                }
                Ok(row(i.to_string(), format!("Layer {}", i + 1), id, "", ""))
            })
            .collect();
    }
    if matches!(view, ComposeServices | ComposeImages | ComposeVolumes) {
        return bounded_lines(output, MAX_ROWS)?
            .filter(|line| !line.is_empty())
            .enumerate()
            .map(|(n, line)| {
                let kind = match view {
                    ComposeServices if plans::resource(line) => "Service",
                    ComposeVolumes if plans::resource(line) => "Volume",
                    ComposeImages if reference(line) => "Image",
                    // Incompatible CLIs emitting full configuration, unresolved
                    // environment variables, or unexpected output fail closed.
                    _ => return Err(Failed),
                };
                Ok(row(n.to_string(), line, kind, "", ""))
            })
            .collect();
    }
    let data: Value = serde_json::from_str(output).map_err(|_| Failed)?;
    let identity = if view == VolumeInfo { "Name" } else { "Id" };
    if data[identity].as_str() != Some(target) {
        return Err(Failed);
    }
    let mut rows = Vec::new();
    for field in properties(view) {
        let name = field.rsplit('.').next().ok_or(Failed)?;
        let value = &data[name];
        if value.is_null() {
            continue;
        }
        let title = match name {
            "Id" => "ID",
            "Os" => "OS",
            "CreatedAt" => "Created",
            "Size" => "Size (bytes)",
            "Type" => "Root filesystem",
            "EnableIPv6" => "IPv6 enabled",
            "Mountpoint" => "Mount path",
            _ => name,
        };
        rows.push(row(name, title, scalar(value)?, "", ""));
    }
    Ok(rows)
}

fn checked_build_image_details(
    target: &str,
    output: TaskResult,
) -> Result<Vec<PanelRow>, RemoteError> {
    if !image_id(target)
        || output.exit_code != 0
        || output.truncated
        || !output.stderr.is_empty()
        || output.stdout.len() > 8192
    {
        return Err(Failed);
    }
    let rows = parse(ImageInfo, target, &output.stdout)?;
    if rows.len() <= 1 {
        return Err(Failed);
    }
    Ok(rows)
}

#[uniffi::export]
impl Session {
    /// Read the exact image ID from the approved build's ordinary Engine path,
    /// never a moving tag or the remembered elevated inventory preference.
    pub async fn inspect_checked_build_image(
        self: Arc<Self>,
        target: String,
    ) -> Result<Vec<PanelRow>, RemoteError> {
        let command = query(ImageInfo, &target, "").ok_or(Failed)?;
        if !self.connected() {
            return Err(Failed);
        }
        let output = self.clone().read_streams_status(command).await?;
        if !self.connected() {
            return Err(RemoteError::Offline);
        }
        checked_build_image_details(&target, output)
    }

    pub async fn docker_detail(
        self: Arc<Self>,
        view: DockerView,
        target: String,
        project: String,
    ) -> Result<Vec<PanelRow>, RemoteError> {
        let command = query(view, &target, &project).ok_or(Failed)?;
        // Compose config reads selected project files and follows includes; never elevate it.
        let elevated_read = matches!(
            view,
            ImageInfo | ImageLayers | ImageMetadata | VolumeInfo | NetworkInfo | NetworkAttachments
        );
        let output = super::access::read(self.clone(), command, elevated_read).await?;
        let rows = if view == ImageMetadata {
            image_metadata::parse(&target, output)?
        } else if view == ComposeProjectContainers {
            compose_state::parse(&output.stdout, &output.stderr)?
        } else {
            parse(view, &target, &output.stdout)?
        };
        if matches!(
            view,
            NetworkAttachments | ComposeProjectContainers | ImageMetadata
        ) && !self.connected()
        {
            return Err(RemoteError::Offline);
        }
        Ok(rows)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_the_expected_resource_and_safe_fields_survive() {
        let id = "f".repeat(64);
        let digest = format!("sha256:{id}");
        let details = query(ImageInfo, &digest, "").unwrap();
        assert!(details.contains("--host unix:///var/run/docker.sock"));
        assert!(!details.contains("Config.Env"));
        assert!(query(NetworkInfo, "short", "").is_none());
        assert!(query(VolumeInfo, "data", "unrelated").is_none());
        let layers = format!(r#"["{digest}","{digest}"]"#);
        assert_eq!(parse(ImageLayers, &digest, &layers).unwrap().len(), 2);
        assert!(parse(ImageLayers, &digest, "[\"wrong\"]").is_err());
        let volume = r#"{"Name":"cache","Driver":"local","Options":{"secret":"private"}}"#;
        assert!(parse(VolumeInfo, "wrong", volume).is_err());
        let rows = parse(VolumeInfo, "cache", volume).unwrap();
        assert_eq!(rows.len(), 2);
        assert!(rows.iter().all(|r| !r.subtitle.contains("private")));
    }

    #[test]
    fn checked_build_image_is_an_exact_clean_ordinary_read() {
        let id = format!("sha256:{}", "a".repeat(64));
        let different = format!("sha256:{}", "b".repeat(64));
        let command = query(ImageInfo, &id, "").unwrap();
        assert!(command.starts_with(ENGINE));
        assert!(command.ends_with(&format!(" -- '{id}'")));
        assert!(!command.contains("sudo") && !command.contains("Env"));
        assert!(query(ImageInfo, "project:latest", "").is_none());
        let details = serde_json::json!({"Id": id, "Size": 12345, "Architecture": "amd64", "Env": "unrequested"});
        let answer = |doc: &Value| TaskResult {
            exit_code: 0,
            truncated: false,
            stdout: doc.to_string(),
            stderr: String::new(),
        };
        let rows = checked_build_image_details(&id, answer(&details)).unwrap();
        assert!(rows.iter().any(|r| r.id == "Size" && r.subtitle == "12345"));
        assert!(!rows.iter().any(|r| r.id == "Env"));
        assert!(checked_build_image_details(&different, answer(&details)).is_err());
        assert!(checked_build_image_details(&id, answer(&serde_json::json!({"Id": id}))).is_err());
        let mut bad = answer(&details);
        bad.stderr = "command diagnostic".into();
        assert!(checked_build_image_details(&id, bad).is_err());
        let mut bad = answer(&details);
        bad.truncated = true;
        assert!(checked_build_image_details(&id, bad).is_err());
        let mut bad = answer(&details);
        bad.exit_code = 1;
        assert!(checked_build_image_details(&id, bad).is_err());
    }

    #[test]
    fn observed_compose_state_does_not_accept_a_config_path() {
        assert!(query(ComposeProjectContainers, "demo", "").is_some());
        assert!(query(ComposeProjectContainers, "demo", "other").is_none());
        assert!(query(ComposeProjectContainers, "src/app/compose.yaml", "").is_none());
    }

    #[test]
    fn compose_config_never_requests_unfiltered_or_resolved_environment() {
        for view in [ComposeServices, ComposeImages, ComposeVolumes] {
            assert!(parse(view, "", &"x\n".repeat(MAX_ROWS + 1)).is_err());
            let plan = query(view, "src/app/compose.yaml", "demo").unwrap();
            assert!(plan.contains("--no-interpolate --no-env-resolution"));
            assert!(plan.contains("--project-name 'demo'"));
            assert!(query(view, "src/app/compose.yaml", "").is_none());
            assert!(query(view, "../outside.yml", "demo").is_none());
            assert!(parse(view, "", "services:\n  environment:\n    secret: example").is_err());
        }
        assert_eq!(
            parse(ComposeImages, "", "nginx:1.2\nexample/api:1")
                .unwrap()
                .len(),
            2
        );
        assert!(parse(ComposeImages, "", "$REGISTRY/name:tag").is_err());
    }
}
