//! Explicit read of one exact, ordinary systemd main unit from a system unit directory.
use crate::{
    ssh::{RemoteError, Session},
    tasks::literal,
};
use std::{collections::BTreeSet, sync::Arc};

const SCRIPT: &str = include_str!("main_file.py");
const MAX_BYTES: usize = 16 * 1024;

fn ordinary_unit(unit: &str) -> bool {
    unit.len() <= 255
        && unit.strip_suffix(".service").is_some_and(|base| {
            base.as_bytes()
                .first()
                .is_some_and(u8::is_ascii_alphanumeric)
                && base
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b"_.-".contains(&b))
        })
}

fn python_command(unit: &str, path: &str) -> String {
    format!(
        "exec /usr/bin/python3 -I -S -c {} {} {}",
        literal(SCRIPT),
        literal(unit),
        literal(path)
    )
}

fn command(unit: &str, path: &str) -> Option<String> {
    (ordinary_unit(unit)
        && ["/usr/lib/systemd/system/", "/lib/systemd/system/"]
            .iter()
            .any(|prefix| path.strip_prefix(prefix) == Some(unit)))
    .then(|| python_command(unit, path))
}

fn drop_in_allowed(unit: &str, path: &str) -> bool {
    ordinary_unit(unit)
        && path.rsplit_once('/').is_some_and(|(parent, name)| {
            let expected = format!("{unit}.d");
            let root = [
                "/etc/systemd/system/",
                "/usr/lib/systemd/system/",
                "/lib/systemd/system/",
            ];
            root.iter()
                .any(|prefix| parent.strip_prefix(prefix) == Some(expected.as_str()))
                && name.len() <= 255
                && name.strip_suffix(".conf").is_some_and(|base| {
                    base.as_bytes()
                        .first()
                        .is_some_and(u8::is_ascii_alphanumeric)
                        && base
                            .bytes()
                            .all(|b| b.is_ascii_alphanumeric() || b"_.-".contains(&b))
                })
        })
}

#[derive(Debug, PartialEq, Eq, uniffi::Record)]
pub struct UnitDropInPaths {
    pub paths: Vec<String>,
    pub partial: bool,
}

fn parse_drop_ins(raw: &str, unit: &str) -> Result<UnitDropInPaths, RemoteError> {
    use RemoteError::Failed;
    if raw.len() > MAX_BYTES {
        return Err(Failed);
    }
    let mut lines = raw.strip_suffix('\n').ok_or(Failed)?.split('\n');
    let partial = match lines.next() {
        Some("unit-drop-ins/1 0") => false,
        Some("unit-drop-ins/1 1") => true,
        _ => return Err(Failed),
    };
    let mut paths = Vec::new();
    let mut seen = BTreeSet::new();
    for path in lines {
        if paths.len() >= 24 || !drop_in_allowed(unit, path) || !seen.insert(path) {
            return Err(Failed);
        }
        paths.push(path.to_owned());
    }
    Ok(UnitDropInPaths { paths, partial })
}

impl Session {
    async fn read_scoped_unit_text(self: Arc<Self>, query: String) -> Result<String, RemoteError> {
        let result = self.clone().read_streams(query).await?;
        if !self.connected() {
            return Err(RemoteError::Offline);
        }
        if result.truncated || !result.stderr.is_empty() || result.stdout.len() > MAX_BYTES {
            return Err(RemoteError::Failed);
        }
        Ok(result.stdout)
    }
}

/// A bounded list of names in the checked directory. The main file is always first.
#[derive(Debug, PartialEq, Eq, uniffi::Record)]
pub struct UnitMainFileLocation {
    pub directory: String,
    pub names: Vec<String>,
    pub partial: bool,
}

fn parse_folder(
    raw: &str,
    unit: &str,
    directory: &str,
) -> Result<UnitMainFileLocation, RemoteError> {
    use RemoteError::Failed;
    if raw.len() > MAX_BYTES {
        return Err(Failed);
    }
    let mut lines = raw.strip_suffix('\n').ok_or(Failed)?.split('\n');
    let partial = match lines.next() {
        Some("unit-folder/1 0") => false,
        Some("unit-folder/1 1") => true,
        _ => return Err(Failed),
    };
    if lines.next() != Some(unit) {
        return Err(Failed);
    }
    let mut names = vec![unit.to_owned()];
    let mut seen = BTreeSet::new();
    seen.insert(unit);
    for name in lines {
        if names.len() >= 96
            || name.is_empty()
            || name.len() > 255
            || matches!(name, "." | "..")
            || !name
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"_.-:@".contains(&b))
            || !seen.insert(name)
        {
            return Err(Failed);
        }
        names.push(name.to_owned());
    }
    Ok(UnitMainFileLocation {
        directory: directory.to_owned(),
        names,
        partial,
    })
}

#[uniffi::export]
impl Session {
    /// Only this single unit/path pair, under the existing verified SSH account.
    pub async fn unit_main_file(
        self: Arc<Self>,
        unit: String,
        path: String,
    ) -> Result<String, RemoteError> {
        let query = command(&unit, &path).ok_or(RemoteError::Failed)?;
        self.read_scoped_unit_text(query).await
    }

    /// Lists only supported paths reported by the selected loaded system unit.
    pub async fn unit_drop_in_paths(
        self: Arc<Self>,
        unit: String,
    ) -> Result<UnitDropInPaths, RemoteError> {
        if !ordinary_unit(&unit) {
            return Err(RemoteError::Failed);
        }
        let query = python_command(&unit, "") + " list-drop-ins";
        parse_drop_ins(&self.read_scoped_unit_text(query).await?, &unit)
    }

    /// Revalidates the exact typed drop-in selection around a bounded no-follow read.
    pub async fn unit_drop_in_file(
        self: Arc<Self>,
        unit: String,
        path: String,
    ) -> Result<String, RemoteError> {
        if !drop_in_allowed(&unit, &path) {
            return Err(RemoteError::Failed);
        }
        self.read_scoped_unit_text(python_command(&unit, &path) + " read-drop-in")
            .await
    }

    /// Does not use SFTP REALPATH or list any directory other than this checked system unit parent.
    pub async fn unit_main_file_location(
        self: Arc<Self>,
        unit: String,
        path: String,
    ) -> Result<UnitMainFileLocation, RemoteError> {
        let query = command(&unit, &path).ok_or(RemoteError::Failed)? + " folder";
        let (directory, _) = path.rsplit_once('/').ok_or(RemoteError::Failed)?;
        let result = self.clone().read_streams(query).await?;
        if !self.connected() {
            return Err(RemoteError::Offline);
        }
        if result.truncated || !result.stderr.is_empty() {
            return Err(RemoteError::Failed);
        }
        parse_folder(&result.stdout, &unit, directory)
    }
}

#[cfg(test)]
mod tests {
    use super::{command, drop_in_allowed, parse_drop_ins, parse_folder};

    #[test]
    fn drop_in_paths_are_exact_direct_conf_files_for_one_unit() {
        let unit = "nginx.service";
        let path = "/etc/systemd/system/nginx.service.d/override.conf";
        let other = "/usr/lib/systemd/system/nginx.service.d/01-stock.conf";
        assert!(drop_in_allowed(unit, path));
        assert_eq!(
            parse_drop_ins(&format!("unit-drop-ins/1 1\n{path}\n{other}\n"), unit)
                .unwrap()
                .paths,
            [path, other]
        );
        assert!(parse_drop_ins(&format!("unit-drop-ins/1 0\n{path}\n{path}\n"), unit).is_err());
        for rejected in [
            "/etc/systemd/system/service.d/override.conf",
            "/etc/systemd/system/other.service.d/override.conf",
            "/etc/systemd/system/nginx.service.d/sub/override.conf",
            "/etc/systemd/system/nginx.service.d/.hidden.conf",
            "/etc/systemd/system/nginx.service.d/override.txt",
            "/run/systemd/system/nginx.service.d/override.conf",
        ] {
            assert!(!drop_in_allowed(unit, rejected));
            assert!(parse_drop_ins(&format!("unit-drop-ins/1 0\n{rejected}\n"), unit).is_err());
        }
    }

    #[test]
    fn folder_response_contains_only_unique_safe_names_with_selected_file_first() {
        let unit = "nginx.service";
        let root = "/usr/lib/systemd/system";
        let result =
            parse_folder("unit-folder/1 1\nnginx.service\nssh.service\n", unit, root).unwrap();
        assert_eq!(result.directory, root);
        assert_eq!(result.names, [unit, "ssh.service"]);
        assert!(result.partial);
        for wrong in [
            "unit-folder/1 0\nother.service\n",
            "unit-folder/1 0\nnginx.service\nnginx.service\n",
            "unit-folder/1 0\nnginx.service\n../ssh.service\n",
            "unit-folder/1 0\nnginx.service\n/ssh.service\n",
            "unit-folder/1 0\nnginx.service\nssh.service\r\n",
        ] {
            assert!(parse_folder(wrong, unit, root).is_err());
        }
    }

    #[test]
    fn request_allows_only_an_exact_ordinary_unit_and_standard_system_path() {
        let unit = "nginx.service";
        for root in ["/lib", "/usr/lib"] {
            let accepted = command(unit, &format!("{root}/systemd/system/{unit}")).unwrap();
            assert!(accepted.starts_with("exec /usr/bin/python3 -I -S -c "));
            assert!(!accepted.contains("sudo"));
        }
        for (unit, path) in [
            (unit, "/etc/systemd/system/nginx.service"),
            (unit, "/usr/lib/systemd/system/other.service"),
            (unit, "/usr/lib/systemd/system/../nginx.service"),
            (
                unit,
                "/usr/lib/systemd/system/nginx.service.d/override.conf",
            ),
            (
                "bad'path.service",
                "/usr/lib/systemd/system/bad'path.service",
            ),
            ("vnc@:1.service", "/usr/lib/systemd/system/vnc@:1.service"),
        ] {
            assert!(command(unit, path).is_none());
        }
    }
}
