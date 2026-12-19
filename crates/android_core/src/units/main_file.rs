//! Explicit read of one exact, ordinary systemd main unit from a system unit directory.
use crate::{
    ssh::{RemoteError, Session},
    tasks::literal,
};
use std::{collections::BTreeSet, sync::Arc};

const SCRIPT: &str = include_str!("main_file.py");
const MAX_BYTES: usize = 16 * 1024;

fn command(unit: &str, path: &str) -> Option<String> {
    let base = unit.strip_suffix(".service")?;
    if unit.len() > 255
        || !base
            .as_bytes()
            .first()
            .is_some_and(u8::is_ascii_alphanumeric)
        || !base
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"_.-".contains(&b))
        || !["/usr/lib/systemd/system/", "/lib/systemd/system/"]
            .iter()
            .any(|prefix| path.strip_prefix(prefix) == Some(unit))
    {
        return None;
    }
    Some(format!(
        "exec /usr/bin/python3 -I -S -c {} {} {}",
        literal(SCRIPT),
        literal(unit),
        literal(path)
    ))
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
        let result = self.clone().read_streams(query).await?;
        if !self.connected() {
            return Err(RemoteError::Offline);
        }
        if result.truncated || !result.stderr.is_empty() || result.stdout.len() > MAX_BYTES {
            return Err(RemoteError::Failed);
        }
        Ok(result.stdout)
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
    use super::{command, parse_folder};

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
