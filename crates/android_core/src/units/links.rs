//! A linked row is only an observation until its exact relationship is rechecked.
use super::{systemctl, valid_unit};
use crate::{
    ssh::{RemoteError, Session},
    store::project_epoch,
    tasks::{hidden, literal},
};
use std::{collections::BTreeMap, collections::BTreeSet, sync::Arc};

const RELATIONS: [&str; 9] = [
    "Requires",
    "Wants",
    "RequiredBy",
    "WantedBy",
    "Before",
    "After",
    "Conflicts",
    "PartOf",
    "BindsTo",
];
const STATUS: [&str; 5] = ["Id", "LoadState", "ActiveState", "SubState", "Description"];
const MAX_METADATA: usize = 16 * 1024;

pub(super) fn source_command(user: bool, parent: &str) -> String {
    format!(
        "{} show --all --property=Id,LoadState,{} -- {}",
        systemctl(user),
        RELATIONS.join(","),
        literal(parent)
    )
}

fn label(name: &str) -> bool {
    // systemd's root mount, slice, and automount can start with a dash.
    // Only the mount is navigable; its argument remains literal after --.
    matches!(name, "-.mount" | "-.slice" | "-.automount")
        || (!name.is_empty()
            && name.len() <= 255
            && !name.starts_with('-')
            && name
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b":_-.@\\".contains(&b)))
}

fn related(parent: &str, target: &str) -> bool {
    if parent == target || !label(target) {
        return false;
    }
    [".service", ".target", ".mount", ".socket"]
        .iter()
        .copied()
        .any(|suffix| {
            target
                .strip_suffix(suffix)
                .is_some_and(|prefix| !prefix.is_empty() && !prefix.ends_with('@'))
        })
}

fn fields<'a>(raw: &'a str, names: &[&str]) -> Option<BTreeMap<&'a str, &'a str>> {
    if raw.len() > MAX_METADATA || raw.contains('\r') {
        return None;
    }
    let mut map = BTreeMap::new();
    for line in raw.strip_suffix('\n')?.split('\n') {
        let (name, value) = line.split_once('=')?;
        if !names.contains(&name) || map.insert(name, value).is_some() {
            return None;
        }
    }
    (map.len() == names.len()).then_some(map)
}

fn admitted(raw: &str, parent: &str, relation: &str, target: &str) -> bool {
    if !valid_unit(parent) || !related(parent, target) || !RELATIONS.contains(&relation) {
        return false;
    }
    let keys = ["Id", "LoadState"]
        .into_iter()
        .chain(RELATIONS)
        .collect::<Vec<_>>();
    let Some(parsed) = fields(raw, &keys) else {
        return false;
    };
    if parsed["Id"] != parent || parsed["LoadState"] != "loaded" {
        return false;
    }
    let mut count = 0;
    let mut found = false;
    for key in RELATIONS {
        let names = parsed[key];
        if names.is_empty() {
            continue;
        }
        let mut seen = BTreeSet::new();
        for name in names.split(' ') {
            count += 1;
            if count > 128 || !label(name) || !seen.insert(name) {
                return false;
            }
            if key == relation && name == target {
                found = true;
            }
        }
    }
    found
}

fn status_command(user: bool, target: &str) -> String {
    format!(
        "{} show --all --property={} -- {}",
        systemctl(user),
        STATUS.join(","),
        literal(target)
    )
}

#[derive(Debug, PartialEq, Eq, uniffi::Record)]
pub struct LinkedUnitState {
    pub name: String,
    pub active: String,
    pub substate: String,
    pub description: Option<String>,
}

fn parse_status(raw: &str, target: &str) -> Option<LinkedUnitState> {
    let parsed = fields(raw, &STATUS)?;
    if parsed["Id"] != target || parsed["LoadState"] != "loaded" {
        return None;
    }
    let active = parsed["ActiveState"];
    if !matches!(
        active,
        "active"
            | "reloading"
            | "inactive"
            | "failed"
            | "activating"
            | "deactivating"
            | "maintenance"
            | "refreshing"
    ) {
        return None;
    }
    let substate = parsed["SubState"];
    if substate.len() > 48
        || !substate
            .as_bytes()
            .first()
            .is_some_and(u8::is_ascii_lowercase)
        || !substate
            .bytes()
            .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-')
    {
        return None;
    }
    let description = parsed["Description"];
    Some(LinkedUnitState {
        name: target.into(),
        active: active.into(),
        substate: substate.into(),
        description: (!description.is_empty()
            && description.len() <= 512
            && !description.chars().any(hidden))
        .then(|| description.to_owned()),
    })
}

#[uniffi::export]
impl Session {
    /// One explicit read-only relationship check. Neither scope nor owner is
    /// changed and a name from another direction is not authority to read it.
    pub async fn linked_unit_state(
        self: Arc<Self>,
        user: bool,
        parent: String,
        relation: String,
        target: String,
    ) -> Result<LinkedUnitState, RemoteError> {
        if !valid_unit(&parent)
            || !RELATIONS.contains(&relation.as_str())
            || !related(&parent, &target)
        {
            return Err(RemoteError::Failed);
        }
        let epoch = project_epoch();
        let source = self
            .clone()
            .read_streams(source_command(user, &parent))
            .await?;
        if source.truncated
            || !source.stderr.is_empty()
            || !admitted(&source.stdout, &parent, &relation, &target)
        {
            return Err(RemoteError::Failed);
        }
        if !self.connected() || project_epoch() != epoch {
            return Err(RemoteError::Offline);
        }
        let status = self
            .clone()
            .read_streams(status_command(user, &target))
            .await?;
        if !self.connected() || project_epoch() != epoch {
            return Err(RemoteError::Offline);
        }
        if status.truncated || !status.stderr.is_empty() {
            return Err(RemoteError::Failed);
        }
        parse_status(&status.stdout, &target).ok_or(RemoteError::Failed)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn source() -> String {
        "Id=nginx.service\nLoadState=loaded\nRequires=-.mount sysinit.target -.slice\nWants=\nRequiredBy=watch.service\nWantedBy=\nBefore=\nAfter=network.target\nConflicts=\nPartOf=\nBindsTo=\n".into()
    }

    #[test]
    fn requires_is_not_reverse_or_ordering_and_root_mount_is_literal() {
        let raw = source();
        for (kind, unit) in [
            ("Requires", "-.mount"),
            ("Requires", "sysinit.target"),
            ("RequiredBy", "watch.service"),
            ("After", "network.target"),
        ] {
            assert!(admitted(&raw, "nginx.service", kind, unit));
        }
        for (kind, unit) in [
            ("Requires", "watch.service"),
            ("RequiredBy", "sysinit.target"),
            ("Requires", "network.target"),
            ("Requires", "tool@.service"),
            ("After", "/etc/systemd/system/network.target"),
            ("Requires", "-force.mount"),
            ("Requires", "-.slice"),
            ("Requires", "*.target"),
            ("Requires", "nginx.service"),
        ] {
            assert!(!admitted(&raw, "nginx.service", kind, unit));
        }
        assert!(status_command(false, "-.mount").ends_with("-- '-.mount'"));
        assert!(status_command(true, "network.target").starts_with("systemctl --user "));
        assert!(source_command(false, "nginx.service").starts_with("systemctl --system "));
    }

    #[test]
    fn incomplete_alias_duplicate_or_malformed_snapshot_never_admits_a_child() {
        let raw = source();
        for replaced in [
            raw.replace("Wants=\n", ""),
            raw.replace("nginx.service", "other.service"),
            raw.replace("LoadState=loaded", "LoadState=not-found"),
            raw.replace(
                "After=network.target",
                "After=network.target network.target",
            ),
            raw.replace("After=network.target", "After=network.target  local.target"),
            format!("{raw}Wants=extra.target\n"),
            raw.trim_end().into(),
        ] {
            assert!(!admitted(&replaced, "nginx.service", "Requires", "-.mount"));
        }
    }

    #[test]
    fn linked_state_reports_exact_values_and_never_accepts_alias_or_unsafe_state() {
        let raw = "Id=-.mount\nLoadState=loaded\nActiveState=active\nSubState=mounted\nDescription=Root filesystem\n";
        let expected = LinkedUnitState {
            name: "-.mount".into(),
            active: "active".into(),
            substate: "mounted".into(),
            description: Some("Root filesystem".into()),
        };
        assert_eq!(parse_status(raw, "-.mount"), Some(expected));
        assert!(parse_status(raw, "other.mount").is_none());
        assert!(
            parse_status(
                &raw.replace("SubState=mounted", "SubState=../mounted"),
                "-.mount"
            )
            .is_none()
        );
        let text = raw.replace("Root filesystem", "Spoof \u{202e}filesystem");
        assert_eq!(parse_status(&text, "-.mount").unwrap().description, None);
    }
}
