//! A deliberately narrow grammar for a new, non-root, user service file.
//! No privileged path, no edits to existing units, no implicit start/enable.
use crate::{
    ssh::Session,
    tasks::{ReviewedTask, literal},
    termux::project_path,
};
use std::sync::Arc;

fn unit_name(name: &str) -> Option<String> {
    let base = name.strip_suffix(".service").unwrap_or(name);
    if base.len() > 80
        || base.starts_with("server-launcher-")
        || base.ends_with(".service")
        || !base
            .as_bytes()
            .first()
            .is_some_and(u8::is_ascii_alphanumeric)
        || !base
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b))
    {
        return None;
    }
    Some(format!("{base}.service"))
}

fn absolute(path: &str) -> bool {
    path.strip_prefix('/').is_some_and(project_path)
}

fn argument(arg: &str) -> bool {
    !arg.is_empty()
        && arg.len() <= 256
        && arg
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || b"-_+./=:@,".contains(&c))
        && !arg.split(['/', '=']).any(|part| part == "..")
}

#[uniffi::export]
pub fn user_unit_draft(
    name: String,
    directory: String,
    executable: String,
    args: Vec<String>,
    restart_on_failure: bool,
) -> Option<String> {
    let unit = unit_name(&name)?;
    if !absolute(&directory)
        || !absolute(&executable)
        || args.len() > 32
        || !args.iter().all(|s| argument(s))
    {
        return None;
    }
    let suffix = if args.is_empty() {
        String::new()
    } else {
        format!(" {}", args.join(" "))
    };
    let restart = if restart_on_failure {
        "on-failure"
    } else {
        "no"
    };
    Some(format!(
        "[Unit]\nDescription={unit}\n\n[Service]\nType=exec\nWorkingDirectory={directory}\nExecStart={executable}{suffix}\nRestart={restart}\nRestartSec=5s\n\n[Install]\nWantedBy=default.target\n"
    ))
}

fn installer(name: &str, directory: &str, executable: &str, bytes: usize) -> Option<String> {
    let unit = literal(&unit_name(name)?);
    let directory = literal(directory);
    let executable = literal(executable);
    // Refuse to mask an existing vendor unit or follow user configuration
    // symlinks. Publish the already complete private file with no-clobber link.
    Some(format!(
        r#"set -eu
umask 077
test "$(id -u)" -ne 0
test -d {directory} && test -f {executable} && test -x {executable} || exit 1
test -z "${{XDG_CONFIG_HOME:-}}" || test "$XDG_CONFIG_HOME" = "$HOME/.config" || exit 1
state=$(systemctl --user --no-pager --no-ask-password show --property=LoadState --value -- {unit}) || test "$state" = not-found
test "$state" = not-found
CDPATH= cd -P "$HOME"
for part in .config systemd user; do
    test ! -L "$part"
    if ! test -d "$part"; then mkdir -- "$part"; fi
    CDPATH= cd -P "$part"
done
test ! -e {unit} && test ! -L {unit} || exit 1
tmp=$(mktemp ./.launcher-unit.XXXXXXXX)
trap 'rm -f -- "$tmp"' EXIT
cat > "$tmp"
test "$(wc -c < "$tmp")" -eq {bytes}
ln -T -- "$tmp" {unit}
printf '%s\n' 'User unit saved. It was not enabled or started.'
systemctl --user --no-pager --no-ask-password daemon-reload"#
    ))
}

#[uniffi::export]
impl Session {
    pub fn prepare_create_unit(
        self: Arc<Self>,
        name: String,
        directory: String,
        executable: String,
        args: Vec<String>,
        restart_on_failure: bool,
    ) -> Option<Arc<ReviewedTask>> {
        let input = user_unit_draft(
            name.clone(),
            directory.clone(),
            executable.clone(),
            args,
            restart_on_failure,
        )?;
        let command = installer(&name, &directory, &executable, input.len())?;
        self.review(command, Some(input))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn service_draft_is_exclusive_non_root_and_never_activated() {
        let draft = user_unit_draft(
            "docs".into(),
            "/srv/docs".into(),
            "/usr/bin/node".into(),
            vec!["app.js".into(), "--port=8080".into()],
            true,
        )
        .unwrap();
        assert!(draft.contains("ExecStart=/usr/bin/node app.js --port=8080\nRestart=on-failure\n"));
        let command = installer("docs.service", "/srv/docs", "/usr/bin/node", draft.len()).unwrap();
        assert!(command.contains("id -u"));
        assert!(command.contains("test \"$state\" = not-found"));
        assert!(command.contains("ln -T -- \"$tmp\" 'docs.service'"));
        assert!(!command.contains("sudo"));
        assert!(!command.contains(" enable --"));
        assert!(!command.contains(" start --"));
    }

    #[test]
    fn rejects_extra_directives_expansions_and_unsafe_names() {
        for name in [
            "bad/name",
            "--now",
            "server-launcher-existing",
            "\nunit",
            "x@",
        ] {
            assert!(unit_name(name).is_none());
        }
        for path in [
            "../srv",
            "/srv/../tmp",
            "/var/%h",
            "/bin/ls\nUser=root",
            "~/bin",
        ] {
            assert!(!absolute(path));
        }
        for arg in [
            "",
            "%p",
            "$HOME",
            "$(echo)",
            "\\x22",
            "--name=../file",
            "x\ny",
            "x;y",
            "x y",
        ] {
            assert!(!argument(arg));
        }
    }
}
