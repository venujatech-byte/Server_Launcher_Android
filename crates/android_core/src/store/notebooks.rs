//! Workspace-scoped, non-credential UI data inside the authenticated vault.
//! Exact-text CAS prevents an older editor or log buffer overwriting a newer one.
use super::{Data, Invalid, Locked, VAULT, VaultError, update};
use serde::de::{Deserializer, Error, MapAccess, Visitor};
use serde_json::Value;
use std::collections::{BTreeMap, HashMap, HashSet};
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

fn project_key(key: &str) -> bool {
    key.len() == 32
        && key
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

// Reject duplicate IDs rather than accepting serde_json's last-key-wins
// interpretation for the top-level project map.
fn projects(json: &str) -> Option<BTreeMap<String, Value>> {
    struct Entries;
    impl<'de> Visitor<'de> for Entries {
        type Value = BTreeMap<String, Value>;
        fn expecting(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
            f.write_str("an object keyed by stable project IDs")
        }
        fn visit_map<A: MapAccess<'de>>(self, mut input: A) -> Result<Self::Value, A::Error> {
            let mut items = BTreeMap::new();
            while let Some((key, value)) = input.next_entry::<String, Value>()? {
                if items.len() >= 64
                    || !project_key(&key)
                    || !value.is_object()
                    || items.insert(key, value).is_some()
                {
                    return Err(A::Error::custom("invalid project entry"));
                }
            }
            Ok(items)
        }
    }
    if json.len() > PAGE_LIMIT {
        return None;
    }
    let mut de = serde_json::Deserializer::from_str(json);
    let parsed = de.deserialize_map(Entries).ok()?;
    de.end().ok()?;
    Some(parsed)
}

pub(super) fn valid_projects(data: &Data, workspace: &str, json: &str) -> bool {
    let servers = data
        .servers
        .get(workspace)
        .map(Vec::as_slice)
        .unwrap_or_default();
    projects(json).is_some_and(|items| {
        items
            .keys()
            .all(|key| servers.iter().filter(|s| s.key == *key).count() == 1)
    })
}

// Called inside the same locked vault update as the server deletion. Metadata
// belongs to the generated key, not the reusable TCP port or human display name.
pub(super) fn forget_project(data: &mut Data, key: &str) -> Result<(), VaultError> {
    let Some(raw) = page(data, &data.active, "projects")? else {
        return Ok(());
    };
    let mut items = projects(raw).ok_or(Invalid)?;
    if items.remove(key).is_none() {
        return Ok(());
    }
    let expected = Zeroizing::new(raw.to_owned());
    let next = if items.is_empty() {
        None
    } else {
        Some(serde_json::to_string(&items).map_err(|_| Invalid)?)
    };
    set_page(
        data,
        data.active.clone(),
        "projects".into(),
        Some(&expected),
        next,
    )
}

fn id(data: &Data, port: u16) -> Option<String> {
    let servers = data.servers.get(&data.active)?;
    let key = &servers.iter().find(|item| item.config.port == port)?.key;
    (project_key(key) && servers.iter().filter(|item| item.key == *key).count() == 1)
        .then(|| key.clone())
}

#[uniffi::export]
pub fn project_id(workspace: String, port: u16) -> Result<Option<String>, VaultError> {
    read(&workspace, |data| Ok(id(data, port)))
}

// This is a display index, not an edit or launch token. One authenticated
// read for the entire active workspace avoids reopening the vault per row.
fn project_index(data: &Data) -> Result<HashMap<u16, String>, VaultError> {
    let mut ids = HashMap::new();
    let mut keys = HashSet::new();
    for server in data.servers.get(&data.active).into_iter().flatten() {
        let port = server.config.port;
        if ids.len() >= 64 || port == 0 || ids.contains_key(&port) {
            return Err(Invalid);
        }
        let key = &server.key;
        if project_key(key) {
            if !keys.insert(key) {
                return Err(Invalid);
            }
            ids.insert(port, key.clone());
        } else {
            // Reserve a legacy row's port for duplicate detection. Never
            // assign an ID to an imported record simply by viewing it.
            ids.insert(port, String::new());
        }
    }
    ids.retain(|_, key| !key.is_empty());
    Ok(ids)
}

#[uniffi::export]
pub fn project_ids(workspace: String) -> Result<HashMap<u16, String>, VaultError> {
    read(&workspace, project_index)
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
        let valid = if key == "projects" {
            valid_projects(data, &workspace, &value)
        } else {
            value.len() <= PAGE_LIMIT
                && matches!(
                    serde_json::from_str::<Value>(&value),
                    Ok(Value::Array(_) | Value::Object(_))
                )
        };
        if !valid {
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
    let project_metadata = key == "projects";
    update(|data| {
        set_page(
            data,
            workspace,
            key,
            expected.as_ref().map(|s| s.as_str()),
            value,
        )?;
        if project_metadata {
            super::PROJECTS.fetch_add(1, std::sync::atomic::Ordering::AcqRel);
        }
        Ok(())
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

    #[test]
    fn inventory_skips_legacy_ids_and_rejects_collisions_without_writing() {
        let mut data = empty();
        let server = SavedServer {
            name: "web".into(),
            cwd: "demo".into(),
            command: "npm start".into(),
            port: 4100,
        };
        for port in 4100..4164 {
            set_server(
                &mut data,
                "phone".into(),
                0,
                Some(SavedServer {
                    port,
                    ..server.clone()
                }),
            )
            .unwrap();
        }
        let key = id(&data, 4100).unwrap();
        let before = serde_json::to_vec(&data).unwrap();
        let map = project_index(&data).unwrap();
        assert_eq!(map.len(), 64);
        assert_eq!(map[&4100], key);
        assert_eq!(serde_json::to_vec(&data).unwrap(), before);
        data.servers.get_mut("phone").unwrap()[1].key = key;
        assert!(project_index(&data).is_err());
        data.servers.get_mut("phone").unwrap()[1].key.clear();
        assert_eq!(project_index(&data).unwrap().len(), 63);
        data.servers.get_mut("phone").unwrap()[1].config.port = 4100;
        assert!(project_index(&data).is_err());
        data.active = "termux".into();
        assert!(project_index(&data).unwrap().is_empty());
    }

    #[test]
    fn project_metadata_tracks_edits_but_cannot_survive_or_reappear_after_delete() {
        let mut data = empty();
        let project = SavedServer {
            name: "first".into(),
            cwd: "demo".into(),
            command: "npm start".into(),
            port: 4100,
        };
        let mut second = project.clone();
        second.port = 4101;
        set_server(&mut data, "phone".into(), 0, Some(project.clone())).unwrap();
        set_server(&mut data, "phone".into(), 0, Some(second)).unwrap();
        let first = id(&data, 4100).unwrap();
        let other = id(&data, 4101).unwrap();
        let json=serde_json::json!({&first:{"customPolicy":true}, &other:{"links":[{"target":"https://example.invalid"}]}}).to_string();
        assert!(valid_projects(&data, "phone", &json));
        assert!(!valid_projects(&data, "termux", &json));
        for bad in [
            r#"[]"#,
            r#"{}{}"#,
            r#"{"bad":{}}"#,
            &format!(r#"{{"{first}":false}}"#),
            &format!(r#"{{"{first}":{{}},"{first}":{{}}}}"#),
        ] {
            assert!(!valid_projects(&data, "phone", bad));
        }
        set_page(
            &mut data,
            "phone".into(),
            "projects".into(),
            None,
            Some(json.clone()),
        )
        .unwrap();
        let mut edited = project.clone();
        edited.port = 4200;
        set_server(&mut data, "phone".into(), 4100, Some(edited)).unwrap();
        assert_eq!(
            page(&data, "phone", "projects").unwrap(),
            Some(json.as_str())
        );
        set_server(&mut data, "phone".into(), 4200, None).unwrap();
        let one = page(&data, "phone", "projects")
            .unwrap()
            .unwrap()
            .to_owned();
        let entries = projects(&one).unwrap();
        assert_eq!(entries.len(), 1);
        assert_eq!(
            entries[&other]["links"][0]["target"],
            "https://example.invalid"
        );
        set_server(&mut data, "phone".into(), 4101, None).unwrap();
        assert_eq!(page(&data, "phone", "projects").unwrap(), None);
        set_server(&mut data, "phone".into(), 0, Some(project)).unwrap();
        assert!(
            set_page(
                &mut data,
                "phone".into(),
                "projects".into(),
                None,
                Some(json)
            )
            .is_err()
        );
        assert_ne!(id(&data, 4100).unwrap(), first);
    }
}
