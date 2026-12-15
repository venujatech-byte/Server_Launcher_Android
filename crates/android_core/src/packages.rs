//! CLI adapters for an already authenticated Linux host. Catalog reads use
//! configured, local metadata only. Mutations are reviewed, never elevated,
//! and never answer confirmation prompts on the user's behalf.
use crate::{
    ssh::{
        RemoteError::{self, Failed},
        Session,
    },
    tasks::{ReviewedTask, literal},
};
use std::sync::Arc;

mod index;
use index::packages;

#[derive(Debug, uniffi::Record)]
pub struct PackageRow {
    pub manager: String,
    pub name: String,
    pub version: String,
    pub arch: String,
}

#[derive(Clone, Copy, uniffi::Enum)]
pub enum PackageAction {
    Install,
    Upgrade,
    Remove,
    Check,
    Download,
}

const INSTALLED: &str = concat!(
    "if command -v apt-get >/dev/null && command -v dpkg-query >/dev/null; then\n",
    r#"printf 'apt\n'; exec dpkg-query -W -f='${db:Status-Status}\t${Package}\t${Version}\t${Architecture}\n'"#,
    "\nelif command -v dnf >/dev/null && command -v rpm >/dev/null; then\n",
    r#"printf 'dnf\n'; exec rpm -qa --qf '%{NAME}\t%{VERSION}-%{RELEASE}\t%{ARCH}\n'"#,
    "\nelif command -v pacman >/dev/null; then\n",
    r#"printf 'pacman\n'; exec pacman -Q"#,
    "\nelif command -v apk >/dev/null; then\n",
    r#"printf 'apk\n'; exec apk info -v"#,
    "\nelse exit 127; fi"
);

fn name_ok(name: &str) -> bool {
    name.len() <= 190
        && name
            .as_bytes()
            .first()
            .is_some_and(u8::is_ascii_alphanumeric)
        && name
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || b"+._-".contains(&c))
}

fn search(query: &str) -> Option<String> {
    if query.len() > 48 || !name_ok(query) || query.contains(['.', '+']) {
        return None;
    }
    let needle = literal(query);
    let pattern = literal(&format!("*{query}*"));
    Some(format!(
        r#"if command -v apt-cache >/dev/null; then
printf 'apt\n'; exec apt-cache search --names-only -- {needle}
elif command -v dnf >/dev/null; then
printf 'dnf\n'; exec dnf --cacheonly --quiet repoquery --available --queryformat '%{{name}}' {pattern}
elif command -v pacman >/dev/null; then
printf 'pacman\n'; exec pacman -Ssq -- {needle}
elif command -v apk >/dev/null; then
printf 'apk\n'; exec apk --no-network search -q {pattern}
else exit 127; fi"#
    ))
}

fn details(manager: &str, name: &str) -> Option<String> {
    if !name_ok(name) {
        return None;
    }
    let quoted = literal(name);
    Some(match manager {
        "apt" => format!("apt-cache show --no-all-versions -- {quoted}"),
        "dnf" => format!("dnf --cacheonly info -- {quoted}"),
        "pacman" => format!("pacman -Qi -- {quoted} || pacman -Si -- {quoted}"),
        "apk" => format!("apk --no-network info -a {quoted}"),
        _ => return None,
    })
}

fn command(manager: &str, name: &str, action: PackageAction) -> Option<String> {
    use PackageAction::*;
    if !name_ok(name) || (manager == "apt" && name.ends_with(['+', '-'])) {
        return None;
    }
    let tool = match (manager, action) {
        ("apt", Install) => "apt-get --no-remove install --",
        ("apt", Upgrade) => "apt-get --no-remove --only-upgrade install --",
        ("apt", Remove) => "apt-get remove --",
        ("apt", Check) => "apt-cache policy --",
        ("apt", Download) => "apt-get download --",
        ("dnf", Install) => "dnf install --",
        ("dnf", Upgrade) => "dnf upgrade --",
        ("dnf", Remove) => "dnf --noautoremove remove --",
        ("dnf", Check) => "dnf --cacheonly info --",
        ("dnf", Download) => "dnf download --",
        ("pacman", Install | Upgrade) => "pacman -S --needed --",
        ("pacman", Remove) => "pacman -R --",
        ("pacman", Check) => "pacman -Si --",
        ("pacman", Download) => "pacman -Sw --cachedir . --",
        ("apk", Install) => "apk add",
        ("apk", Upgrade) => "apk upgrade",
        ("apk", Remove) => "apk del",
        ("apk", Check) => "apk --no-network policy",
        ("apk", Download) => "apk fetch",
        _ => return None,
    };
    let quoted = literal(name);
    let mut plan = String::new();
    if manager == "apt" && !matches!(action, Check) {
        // Older apt-get treats a missing package containing '.' as a regex.
        // Require an exact known name before passing it to the resolver.
        plan.push_str(&format!(
            "apt-cache show --no-all-versions -- {quoted} | grep -Fqx -- {} || exit 1\n",
            literal(&format!("Package: {name}"))
        ));
    }
    if matches!(action, Download) {
        plan.push_str(concat!(
            "umask 077\n",
            "dir=$(mktemp -d \"$HOME/server-launcher-download.XXXXXXXX\") || exit 1\n",
            "CDPATH= cd \"$dir\" || exit 1\n",
            "printf '%s\\n' \"$dir\"\n"
        ));
    }
    plan.push_str(&format!("exec {tool} {quoted}"));
    Some(plan)
}

#[uniffi::export]
impl Session {
    pub async fn packages(self: Arc<Self>) -> Result<Vec<PackageRow>, RemoteError> {
        packages(&self.exec(INSTALLED).await?, false)
    }

    pub async fn search_packages(
        self: Arc<Self>,
        query: String,
    ) -> Result<Vec<PackageRow>, RemoteError> {
        packages(&self.exec(search(&query).ok_or(Failed)?).await?, true)
    }

    pub async fn package_details(
        self: Arc<Self>,
        manager: String,
        name: String,
    ) -> Result<String, RemoteError> {
        self.exec(details(&manager, &name).ok_or(Failed)?).await
    }

    pub fn prepare_package(
        self: Arc<Self>,
        manager: String,
        name: String,
        action: PackageAction,
    ) -> Option<Arc<ReviewedTask>> {
        self.review(command(&manager, &name, action)?, None)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn no_caller_can_invert_an_apt_operation_or_inject_options() {
        for rejected in [
            "foo+", "name-", "--help", "x;true", "x\nbase", "test*", "repo/x",
        ] {
            assert!(command("apt", rejected, PackageAction::Remove).is_none());
        }
        for manager in ["apt", "dnf", "pacman", "apk"] {
            for action in [
                PackageAction::Install,
                PackageAction::Upgrade,
                PackageAction::Remove,
                PackageAction::Download,
                PackageAction::Check,
            ] {
                let plan = command(manager, "foo", action).unwrap();
                assert!(!plan.contains("sudo"));
                assert!(!plan.contains(" -y"));
                assert!(!plan.contains("noconfirm"));
                if matches!(action, PackageAction::Download) {
                    assert!(plan.contains("mktemp -d"));
                }
            }
        }
        assert!(
            command("apt", "demo.x", PackageAction::Install)
                .unwrap()
                .contains("grep -Fqx -- 'Package: demo.x'")
        );
        for bad in ["x|y", "x.*", "--x", "a b", "."] {
            assert!(search(bad).is_none());
        }
        assert!(search("python3").unwrap().contains("--cacheonly"));
    }
}
