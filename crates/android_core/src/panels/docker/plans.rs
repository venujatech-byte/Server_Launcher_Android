//! Reviewed, single-purpose operations. Never accept a free-form option string.
//! Compose and Dockerfiles are executable project input, not a sandbox; select
//! only trusted projects. Builds and pushes may transfer project data.
use super::{ENGINE, full_id, image_id, literal, reference};
use crate::{
    ssh::Session,
    tasks::{ReviewedTask, valid_source},
    termux::project_path,
};
use std::sync::Arc;

#[derive(Clone, Copy, uniffi::Enum)]
pub enum DockerPlan {
    CreateNetwork,
    CreateVolume,
    CreateContainer,
    Tag,
    Build,
    Push,
    ComposeUp,
    ComposeDown,
    ComposeRestart,
    ComposeLogs,
    Save,
    Load,
    RemoveContainer,
    RemoveImage,
    RemoveNetwork,
    RemoveVolume,
    Exec,
}

pub(super) fn resource(name: &str) -> bool {
    name.len() <= 128
        && name
            .as_bytes()
            .first()
            .is_some_and(u8::is_ascii_alphanumeric)
        && name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"_.-".contains(&b))
}

pub(super) fn tagged(reference_text: &str) -> bool {
    reference(reference_text)
        && !reference_text.contains('@')
        && reference_text
            .rsplit('/')
            .next()
            .is_some_and(|last| last.contains(':'))
}

fn binding(raw: &str) -> Option<String> {
    if raw.is_empty() {
        return Some(String::new());
    }
    let (source, dest) = raw.split_once(':')?;
    for port in [source, dest] {
        let value = port.parse::<u16>().ok()?;
        if value == 0 || value.to_string() != port {
            return None;
        }
    }
    Some(format!(" --publish 127.0.0.1:{source}:{dest}/tcp"))
}

pub(super) fn in_home(relative: &str) -> Option<String> {
    if relative != "." && !project_path(relative) {
        return None;
    }
    // Anchor the process in a physical directory before using relative files.
    // Refuse a subdirectory symlink which resolves outside the SSH user's home.
    Some(format!(
        "CDPATH= cd -P \"$HOME\" || exit 1\nroot=$(pwd -P) || exit 1\nCDPATH= cd -P {} || exit 1\ncase \"$(pwd -P)/\" in \"$root\"/*) ;; *) exit 1 ;; esac\n",
        literal(relative)
    ))
}

fn file_location(path: &str) -> Option<(String, String)> {
    if !project_path(path) {
        return None;
    }
    let (dir, file) = path.rsplit_once('/').unwrap_or((".", path));
    Some((in_home(dir)?, literal(&format!("./{file}"))))
}

fn compose(action: DockerPlan, path: &str, project: &str) -> Option<String> {
    let subcommand = match action {
        DockerPlan::ComposeUp => "up --detach --no-build --pull never",
        DockerPlan::ComposeDown => "down",
        DockerPlan::ComposeRestart => "restart",
        DockerPlan::ComposeLogs => "logs --no-color --timestamps --tail=300",
        _ => return None,
    };
    compose_command(path, project, subcommand)
}

pub(super) fn compose_command(
    path: &str,
    project: &str,
    subcommand: &'static str,
) -> Option<String> {
    if !resource(project)
        || project.bytes().any(|b| b.is_ascii_uppercase() || b == b'.')
        || !(path.ends_with(".yaml") || path.ends_with(".yml"))
    {
        return None;
    }
    let (cwd, file) = file_location(path)?;
    // Select ONE exact file/project. Do not load ambient Compose file lists
    // or profiles, remove volumes or build and pull as a side effect of Up.
    Some(format!(
        "{cwd}test -f {file} && test ! -L {file} || exit 1\nunset COMPOSE_FILE COMPOSE_PROJECT_NAME COMPOSE_PROFILES COMPOSE_ENV_FILES || exit 1\n{ENGINE} compose --env-file /dev/null --file {file} --project-name {} {subcommand}",
        literal(project)
    ))
}

fn archive(image: &str, path: &str) -> Option<String> {
    if !image_id(image) || !path.ends_with(".tar") {
        return None;
    }
    let (cwd, file) = file_location(path)?;
    // Same-directory hard-link publication is exclusive. Failure may leave a
    // temporary inode on the remote filesystem, but never a partial final file.
    Some(format!(
        "{cwd}umask 077\ntest ! -e {file} && test ! -L {file} || exit 1\ntmp=$(mktemp ./.launcher-image.XXXXXXXX) || exit 1\ntrap 'rm -f -- \"$tmp\"' EXIT\n({ENGINE} image save -- {}) > \"$tmp\" && ln -T -- \"$tmp\" {file}",
        literal(image)
    ))
}

fn plan(action: DockerPlan, target: &str, value: &str, options: &str) -> Option<String> {
    use DockerPlan::*;
    if !options.is_empty() && !matches!(action, CreateContainer) {
        return None;
    }
    let suffix = match action {
        CreateNetwork if resource(target) && matches!(value, "" | "bridge") => {
            format!("network create --driver bridge -- {}", literal(target))
        }
        CreateVolume if resource(target) && value.is_empty() => {
            format!("volume create -- {}", literal(target))
        }
        CreateContainer if reference(target) && resource(value) => format!(
            "container create --pull=never --name {}{} -- {}",
            literal(value),
            binding(options)?,
            literal(target)
        ),
        Tag if image_id(target) && tagged(value) => {
            format!("image tag -- {} {}", literal(target), literal(value))
        }
        Push if tagged(target) && target.contains('/') && value.is_empty() => {
            format!("image push -- {}", literal(target))
        }
        Build if target != "." && tagged(value) => {
            let cwd = in_home(target)?;
            return Some(format!(
                "{cwd}test -f Dockerfile && test ! -L Dockerfile || exit 1\n{ENGINE} image build --progress=plain --tag {} -- .",
                literal(value)
            ));
        }
        ComposeUp | ComposeDown | ComposeRestart | ComposeLogs => {
            return compose(action, target, value);
        }
        Save => return archive(target, value),
        Load if value.is_empty() && target.ends_with(".tar") => {
            let (cwd, file) = file_location(target)?;
            return Some(format!(
                "{cwd}test -f {file} && test ! -L {file} || exit 1\n{ENGINE} image load --input {file}"
            ));
        }
        RemoveContainer if full_id(target) && value.is_empty() => {
            format!("container rm -- {target}")
        }
        RemoveImage if image_id(target) && value.is_empty() => {
            format!("image rm --no-prune -- {target}")
        }
        RemoveNetwork if full_id(target) && value.is_empty() => format!("network rm -- {target}"),
        RemoveVolume if resource(target) && value.is_empty() => {
            format!("volume rm -- {}", literal(target))
        }
        Exec if full_id(target) && valid_source(value) => {
            format!("container exec --interactive -- {target} sh -s --")
        }
        _ => return None,
    };
    Some(format!("{ENGINE} {suffix}"))
}

#[uniffi::export]
impl Session {
    pub fn prepare_docker_plan(
        self: Arc<Self>,
        action: DockerPlan,
        target: String,
        value: String,
        options: String,
    ) -> Option<Arc<ReviewedTask>> {
        let command = plan(action, &target, &value, &options)?;
        let source = matches!(action, DockerPlan::Exec).then_some(value);
        self.review_docker(command, source)
    }
}

#[cfg(test)]
mod tests {
    use super::{DockerPlan::*, *};

    #[test]
    fn refuses_ambient_flags_and_public_bindings() {
        let create = plan(CreateContainer, "alpine:3.20", "demo", "8080:80").unwrap();
        assert!(create.contains("--pull=never"));
        assert!(create.contains("--publish 127.0.0.1:8080:80/tcp"));
        for bad in [
            "0:80",
            "080:80",
            "80:65536",
            "0.0.0.0:80:80",
            "80:80 --privileged",
        ] {
            assert!(plan(CreateContainer, "a", "b", bad).is_none());
        }
        assert!(plan(CreateVolume, "cache", "", "--driver=other").is_none());
        assert!(plan(CreateNetwork, "net", "host", "").is_none());
        assert!(plan(Push, "user/repo", "", "").is_none());
        assert!(plan(Push, "user/repo:v2", "", "").is_some());
        assert!(plan(Build, ".", "test:main", "").is_none());
        assert!(
            plan(Build, "demo", "test:main", "")
                .unwrap()
                .contains("test ! -L Dockerfile")
        );
    }

    #[test]
    fn destructive_operations_only_address_one_known_resource() {
        let id = "f".repeat(64);
        let digest = format!("sha256:{id}");
        for (action, target) in [
            (RemoveImage, digest.as_str()),
            (RemoveContainer, &id),
            (RemoveNetwork, &id),
            (RemoveVolume, "cache"),
        ] {
            let cmd = plan(action, target, "", "").unwrap();
            assert!(!cmd.contains("--force"));
            assert!(plan(action, "--all", "", "").is_none());
            assert!(plan(action, target, "unexpected", "").is_none());
        }
        assert!(plan(Tag, &digest, "repo/image:test", "").is_some());
        let exec = plan(Exec, &id, "printf test", "").unwrap();
        assert!(exec.ends_with("sh -s --"));
        assert!(!exec.contains("printf test"));
    }

    #[test]
    fn archives_and_compose_files_are_explicit_and_workspace_relative() {
        let digest = format!("sha256:{}", "c".repeat(64));
        let save = plan(Save, &digest, "out/app.tar", "").unwrap();
        assert!(save.contains("mktemp ./.launcher-image"));
        assert!(save.contains("ln -T -- \"$tmp\" './app.tar'"));
        for path in [
            "/etc/demo.tar",
            "../demo.tar",
            "a/../../demo.tar",
            "a/;demo.tar",
            "file.zip",
        ] {
            assert!(plan(Load, path, "", "").is_none());
            assert!(plan(Save, &digest, path, "").is_none());
        }
        for action in [ComposeUp, ComposeDown, ComposeRestart, ComposeLogs] {
            let command = plan(action, "projects/demo.yaml", "demo", "").unwrap();
            assert!(command.contains("--file './demo.yaml' --project-name 'demo'"));
            assert!(!command.contains("--volumes"));
            assert!(plan(action, "demo.yaml", "test;false", "").is_none());
        }
    }
}
