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

#[uniffi::export]
pub fn debian_shell() -> CommandSpec {
    spec("proot-distro", &["login", "debian", "--user", "root"])
}

#[uniffi::export]
pub fn termux_spec(server: SavedServer, debian: bool) -> Option<CommandSpec> {
    if !server.valid() {
        return None;
    }
    let mut out = if debian {
        let mut shell = debian_shell();
        shell.arguments.extend([
            "--work-dir".into(),
            format!("/root/{}", server.cwd),
            "--".into(),
            "npm".into(),
        ]);
        shell
    } else {
        let mut cmd = spec("npm", &[]);
        cmd.workdir.push('/');
        cmd.workdir.push_str(&server.cwd);
        cmd
    };
    out.arguments.extend(
        server
            .command
            .split_ascii_whitespace()
            .skip(1)
            .map(str::to_owned),
    );
    Some(out)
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
            "--work-dir",
            "/root/demo/東京",
            "--",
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
