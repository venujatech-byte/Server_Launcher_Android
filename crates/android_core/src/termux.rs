use crate::store::SavedServer;

const HOME: &str = "/data/data/com.termux/files/home";
const BIN: &str = "/data/data/com.termux/files/usr/bin";

#[derive(uniffi::Record)]
pub struct CommandSpec {
    pub path: String,
    pub arguments: Vec<String>,
    pub workdir: String,
}

fn spec(program: &str, args: &[&str]) -> CommandSpec {
    CommandSpec {
        path: format!("{BIN}/{program}"),
        arguments: args.iter().map(|s| s.to_string()).collect(),
        workdir: HOME.to_string(),
    }
}

#[uniffi::export]
pub fn check_access() -> CommandSpec {
    spec("echo", &["launcher-ok"])
}

#[uniffi::export]
pub fn list_distros() -> CommandSpec {
    spec("proot-distro", &["list", "--quiet"])
}

fn alias_valid(alias: &str) -> bool {
    // Leave five bytes of the ASCII filename for PRoot-Distro's <name>.lock.
    alias.len() <= 250
        && alias
            .as_bytes()
            .first()
            .is_some_and(u8::is_ascii_alphanumeric)
        && alias
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || b"_.-".contains(&c))
}

pub(crate) fn project_path(path: &str) -> bool {
    path.len() <= 512
        && path.split('/').all(|p| {
            !matches!(p, "" | "." | "..")
                && !p.starts_with('-')
                && p.chars().all(|c| c.is_alphanumeric() || "._-".contains(c))
        })
}

// One grammar for vault saves, local Termux, PRoot and remote project launches.
// The project code itself must still be trusted; none of this input is shell syntax.
pub(crate) fn project_argv(server: &SavedServer) -> Option<(&str, Vec<&str>)> {
    let command = server.command.as_str();
    if command == "npm start" {
        return Some(("npm", vec!["start"]));
    }
    if let Some(script) = command.strip_prefix("npm run ") {
        return (!script.is_empty()
            && script.len() <= 80
            && !script.starts_with('-')
            && script
                .bytes()
                .all(|c| c.is_ascii_alphanumeric() || b"_-.:".contains(&c)))
        .then(|| ("npm", vec!["run", script]));
    }
    if let Some(file) = command.strip_prefix("node ") {
        return (project_path(file)
            && [".js", ".cjs", ".mjs"]
                .iter()
                .any(|ext| file.ends_with(ext)))
        .then(|| ("node", vec![file]));
    }
    let port = command
        .strip_prefix("python3 -m http.server ")?
        .strip_suffix(" --bind 127.0.0.1")?;
    (server.port != 0 && port == server.port.to_string()).then(|| {
        (
            "python3",
            vec!["-m", "http.server", port, "--bind", "127.0.0.1"],
        )
    })
}

fn shell(alias: &str) -> CommandSpec {
    // This is the guest account only. PRoot never grants Android root.
    spec("proot-distro", &["login", alias, "--user", "root"])
}

#[uniffi::export]
pub fn distro_shell(alias: String) -> Option<CommandSpec> {
    alias_valid(&alias).then(|| shell(&alias))
}

#[uniffi::export]
pub fn debian_shell() -> CommandSpec {
    shell("debian")
}

fn launch(server: SavedServer, distro: Option<&str>) -> Option<CommandSpec> {
    if !server.valid() {
        return None;
    }
    let (program, args) = project_argv(&server)?;
    let mut out = if let Some(alias) = distro {
        let mut cmd = shell(alias);
        // PRoot can fall back to / after a failed --work-dir. A constant POSIX
        // guard enters the exact directory or aborts; all inputs stay in argv.
        cmd.arguments.extend([
            "--".into(),
            "/bin/sh".into(),
            "-c".into(),
            r#"cd -P "$0" && exec "$@""#.into(),
            format!("/root/{}", server.cwd),
            program.into(),
        ]);
        cmd
    } else {
        let mut cmd = spec(program, &[]);
        cmd.workdir.push('/');
        cmd.workdir.push_str(&server.cwd);
        cmd
    };
    out.arguments.extend(args.into_iter().map(str::to_owned));
    Some(out)
}

#[uniffi::export]
pub fn distro_spec(server: SavedServer, alias: String) -> Option<CommandSpec> {
    if !alias_valid(&alias) {
        return None;
    }
    launch(server, Some(&alias))
}

#[uniffi::export]
pub fn termux_spec(server: SavedServer, debian: bool) -> Option<CommandSpec> {
    launch(server, debian.then_some("debian"))
}

#[test]
fn projects_are_checked_before_becoming_argv() {
    let mut server = SavedServer {
        name: "Demo".into(),
        port: 8080,
        cwd: "apps/docs".into(),
        command: "node src/app.mjs".into(),
    };
    let guest = distro_spec(server.clone(), "ubuntu-24.04".into()).unwrap();
    assert_eq!(
        guest.arguments,
        [
            "login",
            "ubuntu-24.04",
            "--user",
            "root",
            "--",
            "/bin/sh",
            "-c",
            r#"cd -P "$0" && exec "$@""#,
            "/root/apps/docs",
            "node",
            "src/app.mjs"
        ]
    );
    let local = termux_spec(server.clone(), false).unwrap();
    assert_eq!(local.path, format!("{BIN}/node"));
    assert_eq!(local.arguments, ["src/app.mjs"]);
    for length in [64, 65, 250] {
        let alias = "a".repeat(length);
        let shell = distro_shell(alias.clone()).unwrap();
        let project = distro_spec(server.clone(), alias.clone()).unwrap();
        assert_eq!(shell.arguments[1], alias);
        assert_eq!(project.arguments[1], alias);
    }
    for alias in [
        "",
        "..",
        "-x",
        "abc/def",
        "_debian",
        "x\n",
        "x;ls",
        "débían",
        &"a".repeat(251),
        &"a".repeat(255),
        &"a".repeat(256),
    ] {
        assert!(distro_shell(alias.into()).is_none());
        assert!(distro_spec(server.clone(), alias.into()).is_none());
    }
    for command in [
        "node --eval=x.js",
        "node dir/../foo.js",
        "node /outside.js",
        "node x.js --watch",
        "node test.js;sh",
        "node test.mjs\n",
        "node x.json",
        "python3 -m http.server 8080",
        "python3 -m http.server 9000 --bind 127.0.0.1",
        "python3 -m http.server 8080 --bind 0.0.0.0",
    ] {
        server.command = command.into();
        assert!(!server.valid(), "{command}");
        assert!(termux_spec(server.clone(), false).is_none());
    }
    server.command = "python3 -m http.server 8080 --bind 127.0.0.1".into();
    let spec = termux_spec(server, false).unwrap();
    assert_eq!(spec.path, format!("{BIN}/python3"));
    assert_eq!(
        spec.arguments,
        ["-m", "http.server", "8080", "--bind", "127.0.0.1"]
    );
}

#[test]
fn only_reviewed_argv() {
    let mut server = SavedServer {
        name: "unrelated-secret".into(),
        port: 5173,
        cwd: "demo/東京".into(),
        command: "npm run dev".into(),
    };
    let local = termux_spec(server.clone(), false).unwrap();
    assert_eq!(local.path, format!("{BIN}/npm"));
    assert_eq!(local.arguments, ["run", "dev"]);
    assert_eq!(local.workdir, format!("{HOME}/demo/東京"));
    let linux = termux_spec(server.clone(), true).unwrap();
    assert_eq!(
        linux.arguments,
        [
            "login",
            "debian",
            "--user",
            "root",
            "--",
            "/bin/sh",
            "-c",
            r#"cd -P "$0" && exec "$@""#,
            "/root/demo/東京",
            "npm",
            "run",
            "dev"
        ]
    );
    for bad in [
        "a'b", "$(cmd)", "`cmd`", "a\nb", "-x", "../a", "a;b", "/", "a b",
    ] {
        server.cwd = bad.into();
        assert!(termux_spec(server.clone(), true).is_none());
    }
    server.cwd = "project".into();
    server.command = "npm run serve:local".into();
    assert_eq!(
        termux_spec(server.clone(), false).unwrap().arguments,
        ["run", "serve:local"]
    );
    for rejected in [
        "npm start --token secret",
        "npm run --help",
        "npm run ",
        "npm run a;b",
        "npm run $(cmd)",
        "npm run a\nb",
    ] {
        server.command = rejected.into();
        assert!(termux_spec(server.clone(), false).is_none());
    }
}
