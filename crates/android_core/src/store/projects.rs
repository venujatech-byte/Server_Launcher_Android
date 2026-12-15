//! Project identities and saved launch definitions.
use super::*;

impl SavedServer {
    pub fn valid(&self) -> bool {
        !self.name.trim().is_empty()
            && self.name.len() <= 100
            && !self.name.contains(char::is_control)
            && self.port != 0
            && crate::termux::project_argv(self).is_some()
            && crate::termux::project_path(&self.cwd)
    }
}

pub(super) fn set_server(
    data: &mut Data,
    workspace: String,
    port: u16,
    server: Option<SavedServer>,
) -> Result<(), VaultError> {
    if data.active != workspace {
        return Err(Invalid);
    }
    let remove_recent = port != 0 && server.as_ref().is_none_or(|item| item.port != port);
    let list = data.servers.entry(workspace).or_default();
    if let Some(value) = server {
        if !value.valid()
            || list
                .iter()
                .any(|s| s.config.port != port && s.config.port == value.port)
        {
            return Err(Invalid);
        }
        if port == 0 {
            if list.len() >= 64 {
                return Err(Invalid);
            }
            list.push(StoredServer {
                key: format!("{:032x}", u128::from_be_bytes(random()?)),
                config: value,
                extra: Extra::new(),
            });
        } else {
            let saved = list
                .iter_mut()
                .find(|s| s.config.port == port)
                .ok_or(Invalid)?;
            if saved.key.is_empty() {
                saved.key = format!("{:032x}", u128::from_be_bytes(random()?));
            }
            saved.config = value;
        }
    } else {
        let removed = list.remove(
            list.iter()
                .position(|s| s.config.port == port)
                .ok_or(Invalid)?,
        );
        if !removed.key.is_empty() && !list.iter().any(|item| item.key == removed.key) {
            notebooks::forget_project(data, &removed.key)?;
        }
    }
    if remove_recent {
        let old_id = format!("run_{}_{port}", data.active);
        data.recent.retain(|id| id != &old_id);
    }
    Ok(())
}

pub(crate) fn saved_project(workspace: &str, server: &SavedServer) -> Option<String> {
    let guard = VAULT.lock().ok()?;
    let data = guard.as_ref()?.read().ok()?;
    if data.active != workspace {
        return None;
    }
    let entries = data.servers.get(workspace)?;
    let key = &entries.iter().find(|s| s.config == *server)?.key;
    (entries.iter().filter(|s| s.key == *key).count() == 1).then(|| key.clone())
}

#[test]
fn server_edit_retains_unmodeled_fields() {
    let mut data:Data = serde_json::from_str(r#"{"format_version":2,"hosts":[],"active":"phone","servers":{"phone":[{"name":"One","cwd":"one","port":8080,"command":"npm start","key":"original","future":{"flag":true}}]}}"#).unwrap();
    let mut edited = data.servers["phone"][0].config.clone();
    edited.name = "Two".into();
    set_server(&mut data, "phone".into(), 8080, Some(edited)).unwrap();
    let json = serde_json::to_value(data).unwrap();
    let project = &json["servers"]["phone"][0];
    assert_eq!(project["name"], "Two");
    assert_eq!(project["key"], "original");
    assert_eq!(project["future"]["flag"], true);
}

#[test]
fn server_scope() {
    let mut data: Data =
        serde_json::from_str(r#"{"format_version":1,"hosts":[],"active":"phone"}"#).unwrap();
    let mut item = SavedServer {
        name: "Docs".into(),
        cwd: "Projects/docs".into(),
        port: 8000,
        command: "npm start".into(),
    };
    assert!(set_server(&mut data, "termux".into(), 0, Some(item.clone())).is_err());
    set_server(&mut data, "phone".into(), 0, Some(item.clone())).unwrap();
    assert!(set_server(&mut data, "phone".into(), 0, Some(item.clone())).is_err());
    item.cwd = "../other".into();
    assert!(set_server(&mut data, "phone".into(), 8000, Some(item)).is_err());
    record(&mut data.recent, "run_phone_8000".into()).unwrap();
    set_server(&mut data, "phone".into(), 8000, None).unwrap();
    assert!(data.recent.is_empty());
    assert!(data.servers["phone"].is_empty());
}
