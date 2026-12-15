use super::{
    hosts::{accept, pin},
    *,
};

#[test]
fn closing_retires_authority_without_rewriting_or_deleting_the_vault() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("vault");
    let mut slot = Some(Vault {
        path: path.clone(),
        header: [3; HEADER],
        key: Zeroizing::new([4; 32]),
    });
    let data: Data =
        serde_json::from_str(r#"{"format_version":2,"hosts":[],"active":"phone"}"#).unwrap();
    slot.as_ref().unwrap().write(&data).unwrap();
    let original = fs::read(&path).unwrap();
    let (routes, lease) = tokio::sync::watch::channel(Some("fixture".into()));
    let projects = AtomicU64::new(17);
    let epoch = AtomicU64::new(6);
    retire_vault(&mut slot, &routes, &projects, &epoch);
    assert!(slot.is_none());
    assert!(!active(&lease, "fixture"));
    assert_eq!(projects.load(Ordering::Acquire), 18);
    assert_eq!(epoch.load(Ordering::Acquire), 7);
    retire_vault(&mut slot, &routes, &projects, &epoch);
    assert!(slot.is_none());
    assert_eq!(fs::read(path).unwrap(), original);
}

#[test]
fn migration_has_encrypted_backups() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("vault");
    let vault = Vault {
        path: path.clone(),
        header: [9; HEADER],
        key: Zeroizing::new([3; 32]),
    };
    let mut data: Data =
        serde_json::from_str(r#"{"format_version":1,"hosts":[],"active":"phone","future":42}"#)
            .unwrap();
    let mut history = Vec::new();
    for _ in 0..6 {
        vault.write(&data).unwrap();
        history.push(fs::read(&path).unwrap());
        let upgraded = vault.read().unwrap();
        assert_eq!(upgraded.format_version, 2);
        assert_eq!(upgraded.extra["future"], 42);
        let current = fs::read(&path).unwrap();
        vault.read().unwrap();
        assert_eq!(fs::read(&path).unwrap(), current);
    }
    for i in 1..=5 {
        assert_eq!(
            fs::read(path.with_extension(format!("bak.{i}"))).unwrap(),
            history[6 - i]
        );
    }
    assert!(!path.with_extension("bak.6").exists());
    data.format_version = 3;
    vault.write(&data).unwrap();
    let original = fs::read(&path).unwrap();
    assert!(vault.read().is_err());
    assert_eq!(fs::read(&path).unwrap(), original);
    let path = dir.path().join("blocked");
    fs::create_dir(path.with_extension("bak.1")).unwrap();
    data.format_version = 1;
    let blocked = Vault {
        path: path.clone(),
        ..vault
    };
    blocked.write(&data).unwrap();
    let original = fs::read(&path).unwrap();
    assert!(blocked.read().is_err());
    assert_eq!(fs::read(&path).unwrap(), original);
}

#[test]
fn authenticated_round_trip() {
    use std::os::unix::fs::PermissionsExt;
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("vault");
    let mut vault = Vault {
        path: path.clone(),
        header: [7; HEADER],
        key: Zeroizing::new([1; 32]),
    };
    let mut data: Data =
        serde_json::from_str(r#"{"format_version":1,"hosts":[],"active":"phone","future":42}"#)
            .unwrap();
    let mut host = HostConfig {
        id: String::new(),
        name: "Private host".into(),
        address: "example.test".into(),
        port: 22,
        user: "demo".into(),
        directory: String::new(),
        strict: true,
        unlock: false,
        keepalive: 30,
        password_auth: false,
    };
    let mut disguised = host.clone();
    disguised.address.push('\u{202e}');
    assert!(disguised.validate().is_err());
    host.id = save(&mut data, host.clone(), false).unwrap();
    data.hosts[0].extra.insert("unknown".into(), true.into());
    data.hosts[0]
        .put_key(generate(&host.name).unwrap())
        .unwrap();
    assert!(data.hosts[0].put_key(generate("second").unwrap()).is_err());
    let public = data.hosts[0].identity().unwrap().public_key.unwrap();
    assert!(public.starts_with("ssh-ed25519 ") && public.ends_with(&host.name));
    vault.write(&data).unwrap();
    assert_eq!(
        vault.read().unwrap().hosts[0]
            .identity()
            .unwrap()
            .public_key
            .unwrap(),
        public
    );
    let first = fs::read(&path).unwrap();
    assert!(
        !first
            .windows(host.name.len())
            .any(|w| w == host.name.as_bytes())
    );
    assert_eq!(
        fs::metadata(&path).unwrap().permissions().mode() & 0o777,
        0o600
    );
    let mut read = vault.read().unwrap();
    assert_eq!(read.extra["future"], 42);
    assert_eq!(read.hosts[0].extra["unknown"], true);
    assert_eq!(read.active, host.id);
    accept(&mut read, host.clone(), None, "old", false).unwrap();
    assert!(accept(&mut read, host.clone(), Some("old"), "changed", false).is_err());
    assert_eq!(pin(&read, &host).as_deref(), Some("old"));
    accept(&mut read, host.clone(), Some("old"), "changed", true).unwrap();
    assert!(accept(&mut read, host.clone(), Some("old"), "stale", true).is_err());
    host.port = 2222;
    assert!(save(&mut read, host.clone(), false).is_err());
    host.strict = false;
    assert!(accept(&mut read, host.clone(), None, "new", false).is_err());
    host.strict = true;
    accept(&mut read, host.clone(), None, "new", false).unwrap();
    assert_eq!(pin(&read, &host).as_deref(), Some("new"));
    let mut gated = host.clone();
    gated.unlock = true;
    assert!(matches!(save(&mut read, gated, false), Err(Locked)));
    host.port = 0;
    assert!(save(&mut read, host, false).is_err());
    vault.write(&data).unwrap();
    assert_ne!(first, fs::read(&path).unwrap());
    vault.key[0] ^= 1;
    assert!(vault.read().is_err());
    vault.key[0] ^= 1;
    for i in [0, HEADER, first.len() - 1] {
        let mut bad = first.clone();
        bad[i] ^= 1;
        fs::write(&path, bad).unwrap();
        assert!(vault.read().is_err());
    }
    for n in [0, HEADER - 1, HEADER + 4, first.len() - 1] {
        fs::write(&path, &first[..n]).unwrap();
        assert!(vault.read().is_err());
    }
}

#[test]
fn returning_to_a_workspace_never_revives_a_stale_lease() {
    let (route, lease) = tokio::sync::watch::channel(Some("one".into()));
    assert!(active(&lease, "one"));
    assert!(!active(&lease, "two"));
    let epoch = AtomicU64::new(18);
    let reviewed = epoch.load(Ordering::Acquire);
    revoke_routes(&route, &epoch);
    route.send_replace(Some("one".into()));
    assert_ne!(reviewed, epoch.load(Ordering::Acquire));
    // A second write must burn a review even before a session is opened.
    revoke_routes(&route, &epoch);
    revoke_routes(&route, &epoch);
    assert_eq!(epoch.load(Ordering::Acquire), 21);
    route.send_replace(Some("one".into()));
    assert!(!active(&lease, "one"));
    assert!(active(&route.subscribe(), "one"));
}

#[test]
fn recent_actions() {
    let mut list = vec![];
    for id in ["a", "b", "c", "b", "d"] {
        record(&mut list, id.into()).unwrap();
    }
    assert!(record(&mut list, "bad id".into()).is_err());
    assert_eq!(list, ["d", "b", "c"]);
}
