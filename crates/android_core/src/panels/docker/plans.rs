//! Reviewed, single-purpose operations. Never accept a free-form option string.
//! Compose and Dockerfiles are executable project input, not a sandbox; select
//! only trusted projects. Builds and pushes may transfer project data.
use super::{COMMAND_TIMEOUT, ENGINE, IMAGE_TIMEOUT, full_id, image_id, literal, reference};
use crate::{
    ssh::Session,
    tasks::{ReviewedTask, valid_source},
    termux::project_path,
};
use std::sync::Arc;

mod rename;
mod resources;
use resources::ContainerOptions;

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
    CreateContainerFromImage,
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

fn in_home(relative: &str) -> Option<String> {
    if relative != "." && !project_path(relative) {
        return None;
    }
    // Anchor the process in a physical directory before using relative files.
    // Refuse a subdirectory symlink which resolves outside the SSH user's home.
    Some(format!(
        "CDPATH= cd -P \"$HOME\" || exit 1\nroot=$(pwd -P) || exit 1\nCDPATH= cd -P {} || exit 1\nhere=$(pwd -P) || exit 1\ncase \"$here/\" in \"$root\"/*) ;; *) exit 1 ;; esac\n",
        literal(relative)
    ))
}

// A file can live directly in home, but a whole build context must not
// resolve there, even when an ordinary-looking folder is a symlink.
pub(super) fn build_directory(relative: &str) -> Option<String> {
    if relative == "." {
        return None;
    }
    let mut cwd = in_home(relative)?;
    cwd.push_str("test \"$here\" != \"$root\" || exit 1\n");
    Some(cwd)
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

fn plan(
    action: DockerPlan,
    target: &str,
    value: &str,
    options: Option<ContainerOptions>,
) -> Option<String> {
    use DockerPlan::*;
    if options.is_some() && !matches!(action, CreateContainer | CreateContainerFromImage) {
        return None;
    }
    let suffix = match action {
        CreateNetwork if resource(target) && matches!(value, "" | "bridge") => {
            format!("network create --driver bridge -- {}", literal(target))
        }
        CreateVolume if resource(target) && value.is_empty() => {
            format!("volume create -- {}", literal(target))
        }
        CreateContainer | CreateContainerFromImage
            if (if matches!(action, CreateContainerFromImage) {
                image_id(target)
            } else {
                reference(target)
            }) && resource(value) =>
        {
            let id = literal(target);
            let create = format!(
                "{ENGINE} container create --pull=never --name {}{} -- {id}",
                literal(value),
                options.unwrap_or_default().flags()?,
            );
            if matches!(action, CreateContainerFromImage) {
                // Recheck the exact local ID on the same cleared, fixed socket.
                // Moby's full sha256 reference resolves by digest, not by tag.
                return Some(format!(
                    "actual=$({ENGINE} image inspect --format '{{{{.Id}}}}' -- {id}) || exit 75\n\
                     [ \"$actual\" = {id} ] || exit 75\n{create}"
                ));
            }
            return Some(create);
        }
        Tag if image_id(target) && tagged(value) => {
            format!("image tag -- {} {}", literal(target), literal(value))
        }
        Push if tagged(target) && target.contains('/') && value.is_empty() => {
            format!("image push -- {}", literal(target))
        }
        Build if tagged(value) => {
            let cwd = build_directory(target)?;
            return Some(format!(
                r#"{cwd}test -f Dockerfile && test ! -L Dockerfile || exit 1
for f in .dockerignore Dockerfile.dockerignore; do
    test ! -L "$f" || exit 1
    test ! -e "$f" || test -f "$f" || exit 1
done
{ENGINE} image build --progress=plain --tag {} -- ."#,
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

fn job_timeout(action: DockerPlan) -> std::time::Duration {
    use DockerPlan::*;
    match action {
        Build | Push | Save | Load => IMAGE_TIMEOUT,
        _ => COMMAND_TIMEOUT,
    }
}

#[uniffi::export]
impl Session {
    pub fn prepare_docker_plan(
        self: Arc<Self>,
        action: DockerPlan,
        target: String,
        value: String,
        options: Option<ContainerOptions>,
    ) -> Option<Arc<ReviewedTask>> {
        let command = plan(action, &target, &value, options)?;
        let source = matches!(action, DockerPlan::Exec).then_some(value);
        if matches!(action, DockerPlan::CreateContainerFromImage) {
            // Only a complete verified SSH reply can acknowledge this create.
            self.review_complete_stderr(command)
        } else {
            self.review_docker(command, source, job_timeout(action))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::{DockerPlan::*, *};

    #[test]
    fn only_image_io_gets_extra_execution_time() {
        for action in [Build, Push, Save, Load] {
            assert_eq!(job_timeout(action).as_secs(), 1800);
        }
        for action in [
            Exec,
            RemoveImage,
            Tag,
            ComposeUp,
            CreateContainer,
            CreateContainerFromImage,
        ] {
            assert_eq!(job_timeout(action).as_secs(), 120);
        }
    }

    #[test]
    fn selected_image_create_has_a_fixed_digest_preflight_and_no_publish_or_pull_fallback() {
        let id = format!("sha256:{}", "a".repeat(64));
        let script = plan(CreateContainerFromImage, &id, "demo", None).unwrap();
        assert!(script.contains(&format!("image inspect --format '{{{{.Id}}}}' -- '{id}'")));
        assert!(script.contains(&format!("[ \"$actual\" = '{id}' ] || exit 75")));
        assert!(script.ends_with(&format!("-- '{id}'")));
        assert_eq!(script.matches("container create --pull=never").count(), 1);
        assert!(!script.contains("container start"));
        for wrong in [
            "alpine:3.20",
            "aaaaaa",
            "sha256:abc",
            "--privileged",
            "alpine@sha256:abc",
        ] {
            assert!(plan(CreateContainerFromImage, wrong, "demo", None).is_none());
        }
        assert!(plan(CreateContainerFromImage, &id, "-wrong", None).is_none());
        assert!(plan(CreateContainer, "alpine:3.20", "demo", None).is_some());
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn image_selection_mismatch_never_reaches_container_create() {
        use std::process::Command;
        let id = format!("sha256:{}", "a".repeat(64));
        let script = plan(CreateContainerFromImage, &id, "demo", None)
            .unwrap()
            .replace(ENGINE, "fixture_engine");
        assert!(!script.contains("docker --host"));
        let fixture = r#"
observed=$1
fixture_engine() {
    case "$1:$2" in
        image:inspect) printf '%s\n' "$observed" ;;
        container:create) printf '%s\n' 'fixture create' ;;
        *) exit 90 ;;
    esac
}
"#;
        for (observed, expected, stdout) in [
            (id.as_str(), 0, "fixture create\n"),
            ("sha256:different", 75, ""),
            ("", 75, ""),
        ] {
            let result = Command::new("/bin/sh")
                .args(["-c", &format!("{fixture}\n{script}"), "fixture", observed])
                .env_clear()
                .output()
                .unwrap();
            assert_eq!(result.status.code(), Some(expected));
            assert_eq!(result.stdout, stdout.as_bytes());
        }
    }

    #[test]
    fn refuses_ambient_flags_and_public_bindings() {
        let ports = |s: &str| ContainerOptions {
            ports: s.into(),
            ..Default::default()
        };
        let create = plan(
            CreateContainer,
            "alpine:3.20",
            "demo",
            Some(ports("8080:80")),
        )
        .unwrap();
        assert!(create.contains("--pull=never"));
        assert!(create.contains("--publish 127.0.0.1:8080:80/tcp"));
        for bad in [
            "0:80",
            "080:80",
            "80:65536",
            "0.0.0.0:80:80",
            "80:80 --privileged",
        ] {
            assert!(plan(CreateContainer, "a", "b", Some(ports(bad))).is_none());
        }
        assert!(plan(CreateVolume, "cache", "", Some(ports("80:80"))).is_none());
        assert!(plan(CreateNetwork, "net", "host", None).is_none());
        assert!(plan(Push, "user/repo", "", None).is_none());
        assert!(plan(Push, "user/repo:v2", "", None).is_some());
        assert!(plan(Build, ".", "test:main", None).is_none());
        assert!(
            plan(Build, "demo", "test:main", None)
                .unwrap()
                .contains("test ! -L Dockerfile")
        );
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn build_preflight_requires_a_subfolder_and_plain_ignore_files() {
        use std::{fs, os::unix::fs::symlink, process::Command};
        let home = tempfile::tempdir().unwrap();
        let root = home.path();
        let web = root.join("web");
        fs::create_dir(&web).unwrap();
        fs::write(root.join("Dockerfile"), "").unwrap();
        fs::write(web.join("Dockerfile"), "").unwrap();
        symlink(".", root.join("alias")).unwrap();

        // Only shell builtins; never invoke the engine.
        let check = |action, target, value| {
            let command = plan(action, target, value, None).unwrap();
            let (prefix, _) = command.split_once(ENGINE).unwrap();
            Command::new("sh")
                .env_clear()
                .env("HOME", root)
                .args(["-c", prefix])
                .status()
                .unwrap()
                .success()
        };
        assert!(!check(Build, "alias", "web:v1"));
        fs::write(root.join("app.tar"), "").unwrap();
        assert!(check(Load, "app.tar", ""));
        assert!(check(Build, "web", "web:v1"));
        for name in [".dockerignore", "Dockerfile.dockerignore"] {
            let file = web.join(name);
            symlink("Dockerfile", &file).unwrap();
            assert!(!check(Build, "web", "web:v1"));
            fs::remove_file(&file).unwrap();
            fs::create_dir(&file).unwrap();
            assert!(!check(Build, "web", "web:v1"));
            fs::remove_dir(&file).unwrap();
            fs::write(&file, "").unwrap();
            assert!(check(Build, "web", "web:v1"));
        }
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
            let cmd = plan(action, target, "", None).unwrap();
            assert!(!cmd.contains("--force"));
            assert!(plan(action, "--all", "", None).is_none());
            assert!(plan(action, target, "unexpected", None).is_none());
        }
        assert!(plan(Tag, &digest, "repo/image:test", None).is_some());
        let exec = plan(Exec, &id, "printf test", None).unwrap();
        assert!(exec.ends_with("sh -s --"));
        assert!(!exec.contains("printf test"));
    }

    #[test]
    fn archives_and_compose_files_are_explicit_and_workspace_relative() {
        let digest = format!("sha256:{}", "c".repeat(64));
        let save = plan(Save, &digest, "out/app.tar", None).unwrap();
        assert!(save.contains("mktemp ./.launcher-image"));
        assert!(save.contains("ln -T -- \"$tmp\" './app.tar'"));
        for path in [
            "/etc/demo.tar",
            "../demo.tar",
            "a/../../demo.tar",
            "a/;demo.tar",
            "file.zip",
        ] {
            assert!(plan(Load, path, "", None).is_none());
            assert!(plan(Save, &digest, path, None).is_none());
        }
        for action in [ComposeUp, ComposeDown, ComposeRestart, ComposeLogs] {
            let command = plan(action, "projects/demo.yaml", "demo", None).unwrap();
            assert!(command.contains("--file './demo.yaml' --project-name 'demo'"));
            assert!(!command.contains("--volumes"));
            assert!(plan(action, "demo.yaml", "test;false", None).is_none());
        }
    }
}
