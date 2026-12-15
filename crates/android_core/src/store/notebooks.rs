//! Workspace-scoped, non-credential UI data inside the authenticated vault.
//! Exact-text CAS prevents an older editor or log buffer overwriting a newer one.
use super::{Data, Invalid, Locked, VAULT, VaultError, update};
use std::collections::BTreeMap;
use zeroize::Zeroizing;

pub(super) type Books = BTreeMap<String, BTreeMap<String, Zeroizing<String>>>;
const PAGE_LIMIT: usize = 256 * 1024;
const TOTAL_LIMIT: usize = 4 * 1024 * 1024;

fn read<T>(
    workspace: &str,
    extract: impl FnOnce(&Data) -> Result<T, VaultError>,
) -> Result<T, VaultError> {
    let guard = VAULT.lock().map_err(|_| Locked)?;
    let data = guard.as_ref().ok_or(Locked)?.read()?;
    if data.active != workspace {
        return Err(Invalid);
    }
    extract(&data)
}

fn id(data: &Data, port: u16) -> Option<String> {
    data.servers
        .get(&data.active)?
        .iter()
        .find(|item| item.config.port == port && !item.key.is_empty())
        .map(|item| item.key.clone())
}

#[uniffi::export]
pub fn project_id(workspace: String, port: u16) -> Result<Option<String>, VaultError> {
    read(&workspace, |data| Ok(id(data, port)))
}

fn page<'a>(data: &'a Data, workspace: &str, key: &str) -> Result<Option<&'a str>, VaultError> {
    if workspace != data.active
        || !matches!(
            key,
            "commands"
                | "scripts"
                | "logs"
                | "shortcuts"
                | "projects"
                | "docker"
                | "http"
                | "desktop"
        )
    {
        return Err(Invalid);
    }
    Ok(data
        .android_notebooks
        .get(workspace)
        .and_then(|pages| pages.get(key))
        .map(|s| s.as_str()))
}

#[uniffi::export]
pub fn read_notebook(workspace: String, key: String) -> Result<Option<String>, VaultError> {
    read(&workspace, |data| {
        Ok(page(data, &workspace, &key)?.map(str::to_owned))
    })
}

fn set_page(
    data: &mut Data,
    workspace: String,
    key: String,
    expected: Option<&str>,
    value: Option<String>,
) -> Result<(), VaultError> {
    let current = page(data, &workspace, &key)?;
    if current != expected {
        return Err(Invalid);
    }
    if let Some(value) = value {
        let value = Zeroizing::new(value);
        if value.len() > PAGE_LIMIT
            || !matches!(
                serde_json::from_str::<serde_json::Value>(&value),
                Ok(serde_json::Value::Array(_) | serde_json::Value::Object(_))
            )
        {
            return Err(Invalid);
        }
        let used = data
            .android_notebooks
            .values()
            .flat_map(|pages| pages.values())
            .map(|item| item.len())
            .sum::<usize>();
        if used - current.map_or(0, str::len) + value.len() > TOTAL_LIMIT {
            return Err(Invalid);
        }
        data.android_notebooks
            .entry(workspace)
            .or_default()
            .insert(key, value);
    } else if let Some(pages) = data.android_notebooks.get_mut(&workspace) {
        pages.remove(&key);
        if pages.is_empty() {
            data.android_notebooks.remove(&workspace);
        }
    }
    Ok(())
}

#[uniffi::export]
pub fn save_notebook(
    workspace: String,
    key: String,
    expected: Option<String>,
    value: Option<String>,
) -> Result<(), VaultError> {
    let expected = expected.map(Zeroizing::new);
    update(|data| {
        set_page(
            data,
            workspace,
            key,
            expected.as_ref().map(|s| s.as_str()),
            value,
        )
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::store::{HEADER, SavedServer, Vault, set_server};

    fn empty() -> Data {
        serde_json::from_str(r#"{"format_version":2,"hosts":[],"active":"phone","future":42}"#)
            .unwrap()
    }

    #[test]
    fn exact_cas_ignores_neither_stale_edits_nor_workspace_changes() {
        let mut data = empty();
        let value = r#"[ { "title": "private-title" } ]"#;
        set_page(
            &mut data,
            "phone".into(),
            "commands".into(),
            None,
            Some(value.into()),
        )
        .unwrap();
        assert!(set_page(&mut data, "phone".into(), "commands".into(), None, None).is_err());
        assert!(
            set_page(
                &mut data,
                "phone".into(),
                "commands".into(),
                Some("[]"),
                Some("[]".into())
            )
            .is_err()
        );
        assert!(page(&data, "termux", "commands").is_err());
        assert!(page(&data, "phone", "password").is_err());
        for key in ["http", "desktop", "docker"] {
            assert_eq!(page(&data, "phone", key).unwrap(), None);
        }
        data.active = "termux".into();
        assert!(
            set_page(
                &mut data,
                "phone".into(),
                "commands".into(),
                Some(value),
                None
            )
            .is_err()
        );
        assert_eq!(page(&data, "termux", "commands").unwrap(), None);
        data.active = "phone".into();

        let dir = tempfile::tempdir().unwrap();
        let vault = Vault {
            path: dir.path().join("vault"),
            header: [8; HEADER],
            key: Zeroizing::new([7; 32]),
        };
        vault.write(&data).unwrap();
        assert!(
            !std::fs::read(&vault.path)
                .unwrap()
                .windows(13)
                .any(|p| p == b"private-title")
        );
        let mut read = vault.read().unwrap();
        assert_eq!(read.extra["future"], 42);
        assert_eq!(page(&read, "phone", "commands").unwrap(), Some(value));
        set_page(
            &mut read,
            "phone".into(),
            "commands".into(),
            Some(value),
            None,
        )
        .unwrap();
        assert!(read.android_notebooks.is_empty());
    }

    #[test]
    fn bounded_documents_and_stable_project_keys() {
        let mut data = empty();
        for invalid in [
            "null",
            "[",
            "1",
            &format!(r#"["{}"]"#, "x".repeat(PAGE_LIMIT)),
        ] {
            assert!(
                set_page(
                    &mut data,
                    "phone".into(),
                    "logs".into(),
                    None,
                    Some(invalid.into())
                )
                .is_err()
            );
        }
        let mut project = SavedServer {
            name: "Demo".into(),
            cwd: "demo".into(),
            command: "npm start".into(),
            port: 3000,
        };
        set_server(&mut data, "phone".into(), 0, Some(project.clone())).unwrap();
        let original = id(&data, 3000).unwrap();
        project.port = 8080;
        set_server(&mut data, "phone".into(), 3000, Some(project.clone())).unwrap();
        assert_eq!(id(&data, 8080).as_deref(), Some(original.as_str()));
        set_server(&mut data, "phone".into(), 8080, None).unwrap();
        set_server(&mut data, "phone".into(), 0, Some(project)).unwrap();
        assert_ne!(id(&data, 8080).unwrap(), original);
    }
}
