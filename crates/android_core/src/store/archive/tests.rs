use super::*;

const PASS: &[u8] = b"temporary archive example";

fn data() -> Data {
    serde_json::from_str(
        r#"{
       "format_version":2, "active":"phone", "recent":["home"], "future":true,
       "hosts":[{"id":"1234567890abcdef1234567890abcdef","name":"Sample","address":"host.invalid",
          "port":22,"user":"test","directory":"/tmp","strict":false,"unlock":false,
          "keepalive":15,"password_auth":true,"password":"fixture-only","fingerprint":"old-key"}],
       "servers":{"phone":[{"name":"Example","port":8080,"cwd":"work","command":"npm start"}]},
       "android_notebooks":{"phone":{"commands":"[]","logs":"[\"private log\"]","desktop":"[]"}}
    }"#,
    )
    .unwrap()
}

pub(super) fn fixture() -> (tempfile::TempDir, Vault) {
    let dir = tempfile::tempdir().unwrap();
    let v = Vault {
        path: dir.path().join("vault"),
        header: [5; HEADER],
        key: Zeroizing::new([7; 32]),
    };
    v.write(&data()).unwrap();
    (dir, v)
}

fn pending(v: &Vault) -> Pending {
    let destination = Destination::capture(v).unwrap();
    let mut next = data();
    next.hosts[0].config.name = "Restored".into();
    Pending {
        destination,
        encrypted: seal_candidate(v, &next).unwrap(),
        issued: Instant::now(),
    }
}

#[test]
fn default_export_excludes_credentials_device_trust_cache_and_unknowns() {
    let mut selected = data();
    selected.hosts[0].auto_mode = Some(HostAutoMode::Tailscale);
    let mut doc = portable::capture(selected, false).unwrap();
    let host = &doc.data.hosts[0];
    assert!(host.config.strict);
    assert!(host.fingerprint.is_none() && host.key.is_none() && host.password.is_none());
    assert_eq!(doc.data.android_notebooks["phone"].len(), 1);
    assert!(doc.data.android_notebooks["phone"].contains_key("commands"));
    assert!(doc.data.extra.is_empty() && doc.data.recent.is_empty());
    assert!(doc.data.hosts[0].auto_mode.is_none());
    doc.data.hosts[0].auto_mode = Some(HostAutoMode::Tailscale);
    assert!(portable::validate(&doc.data).is_err());
    let mut with_id = portable::capture(data(), true).unwrap();
    assert!(with_id.data.hosts[0].password.is_some());
    assert_eq!(portable::rewrap(&mut with_id.data, false).unwrap(), 1);
    assert!(with_id.data.hosts[0].password.is_none());
}

#[test]
fn password_archive_round_trips_and_rejects_changed_password_or_ciphertext() {
    let doc = portable::capture(data(), true).unwrap();
    assert!(portable::seal(&doc, b"weak").is_err());
    let mut sealed = portable::seal(&doc, PASS).unwrap();
    assert!(!sealed.windows(12).any(|w| w == b"fixture-only"));
    let restored = portable::open(&sealed, PASS).unwrap();
    assert_eq!(
        restored.data.hosts[0].password.as_ref().unwrap().as_str(),
        "fixture-only"
    );
    assert!(portable::open(&sealed, b"another wrong phrase").is_err());
    *sealed.last_mut().unwrap() ^= 1;
    assert!(portable::open(&sealed, PASS).is_err());
    sealed[4] = 255;
    assert!(portable::open(&sealed, PASS).is_err());
}

#[test]
fn protects_credentials_or_fails_closed_without_an_android_gate() {
    let mut doc = portable::capture(data(), true).unwrap();
    doc.data.hosts[0].config.unlock = true;
    assert!(portable::rewrap(&mut doc.data, true).is_err());
    assert!(portable::capture(doc.data, true).is_err());
    assert!(verified_auth().is_err());
}

#[test]
fn never_accepts_grants_or_unsafe_data_from_a_portable_document() {
    let mut doc = portable::capture(data(), false).unwrap();
    doc.data.hosts[0].fingerprint = Some("injected".into());
    assert!(portable::validate(&doc.data).is_err());
    doc.data.hosts[0].fingerprint = None;
    doc.data.hosts[0].config.strict = false;
    assert!(portable::validate(&doc.data).is_err());
    doc.data.hosts[0].config.strict = true;
    doc.data
        .android_notebooks
        .get_mut("phone")
        .unwrap()
        .insert("desktop".into(), Zeroizing::new("[]".into()));
    assert!(portable::validate(&doc.data).is_err());
    doc.data.android_notebooks.clear();
    doc.data.servers.get_mut("phone").unwrap()[0].config.cwd = "../outside".into();
    assert!(portable::validate(&doc.data).is_err());
}

#[test]
fn review_is_read_only_and_cancel_wrong_phrase_or_replay_cannot_write() {
    let (_dir, v) = fixture();
    let original = read_file(&v.path).unwrap();
    let review = || review(&v, Destination::capture(&v).unwrap(), data(), 123, 0).unwrap();
    let cancelled = review();
    assert_eq!(cancelled.summary().hosts, 1);
    assert_eq!(cancelled.summary().credentials, 1);
    cancelled.cancel();
    assert!(cancelled.confirm("RESTORE".into()).is_err());
    let wrong = review();
    assert!(wrong.confirm("restore".into()).is_err());
    assert!(wrong.confirm("RESTORE".into()).is_err());
    assert_eq!(read_file(&v.path).unwrap(), original);
    assert!(!safety_path(&v).exists());
}

#[test]
fn only_this_phone_can_review_and_switching_away_invalidates_the_candidate() {
    let (_dir, vault) = fixture();
    for other in ["termux", "1234567890abcdef1234567890abcdef"] {
        let stale = pending(&vault);
        let mut away = data();
        away.active = other.into();
        vault.write(&away).unwrap();
        let before = read_file(&vault.path).unwrap();
        assert!(matches!(Destination::capture(&vault), Err(Invalid)));
        assert!(matches!(stale.prepare(&vault), Err(Invalid)));
        assert_eq!(read_file(&vault.path).unwrap(), before);
        assert!(!safety_path(&vault).exists());
        vault.write(&data()).unwrap();
    }
}

#[test]
fn stale_expired_and_corrupt_candidates_never_displace_a_generation() {
    let (_dir, v) = fixture();
    let mut expired = pending(&v);
    expired.issued -= EXPIRY;
    assert!(expired.prepare(&v).is_err());
    let mut corrupt = pending(&v);
    *corrupt.encrypted.last_mut().unwrap() ^= 1;
    assert!(corrupt.prepare(&v).is_err());
    let stale = pending(&v);
    v.write(&data()).unwrap();
    let fresh = read_file(&v.path).unwrap();
    assert!(stale.prepare(&v).is_err());
    assert_eq!(read_file(&v.path).unwrap(), fresh);
    assert!(!safety_path(&v).exists());
}

#[test]
fn safety_copy_is_exact_encrypted_authenticated_and_restorable() {
    let (_dir, v) = fixture();
    let change = pending(&v);
    change.prepare(&v).unwrap();
    let safety = read_file(&safety_path(&v)).unwrap();
    assert_eq!(safety, change.destination.previous);
    assert!(!safety.windows(12).any(|w| w == b"fixture-only"));
    assert_eq!(read_file(&v.path).unwrap(), safety);
    assert_eq!(change.install(&v), RestoreStatus::Restored);
    assert_eq!(v.read().unwrap().hosts[0].config.name, "Restored");
    assert_eq!(
        authenticated(&v, &safety).unwrap().hosts[0].config.name,
        "Sample"
    );
}

#[test]
fn corrupt_rollback_prevents_restore_without_migration_or_replacement() {
    let (_dir, v) = fixture();
    let change = pending(&v);
    let mut bad = change.destination.previous.clone();
    *bad.last_mut().unwrap() ^= 1;
    fs::write(safety_path(&v), &bad).unwrap();
    assert!(change.prepare(&v).is_err());
    assert_eq!(read_file(&safety_path(&v)).unwrap(), bad);
    assert_eq!(read_file(&v.path).unwrap(), change.destination.previous);
    assert!(!safety_path(&v).with_extension("bak.1").exists());
}

#[test]
fn legacy_safety_generation_is_never_migrated_by_an_inspection() {
    let (dir, v) = fixture();
    let change = pending(&v);
    let old = Vault {
        path: safety_path(&v),
        header: v.header,
        key: v.key.clone(),
    };
    let mut legacy = data();
    legacy.format_version = 1;
    old.write(&legacy).unwrap();
    let original = read_file(&old.path).unwrap();
    assert!(change.prepare(&v).is_err());
    assert_eq!(read_file(&old.path).unwrap(), original);
    assert_eq!(read_file(&v.path).unwrap(), change.destination.previous);
    assert_eq!(fs::read_dir(dir.path()).unwrap().count(), 2);
}

#[test]
fn symlink_or_oversized_safety_slot_fails_before_writing() {
    let (dir, v) = fixture();
    let change = pending(&v);
    let other = dir.path().join("not-managed");
    fs::write(&other, &change.destination.previous).unwrap();
    std::os::unix::fs::symlink(&other, safety_path(&v)).unwrap();
    assert!(change.prepare(&v).is_err());
    assert_eq!(read_file(&other).unwrap(), change.destination.previous);
    let oversized = dir.path().join("oversized");
    fs::File::create(&oversized)
        .unwrap()
        .set_len(LIMIT as u64 + 1)
        .unwrap();
    assert!(read_file(&oversized).is_err());
}

#[test]
fn options_can_only_reference_one_exact_project_in_their_own_workspace() {
    let (_dir, v) = fixture();
    let id = "00001111222233334444555566667777";
    let mut source = data();
    source.servers.get_mut("phone").unwrap()[0].key = id.to_owned();
    let options = format!(r#"{{"{id}":{{"name":"Example"}}}}"#);
    source
        .android_notebooks
        .get_mut("phone")
        .unwrap()
        .insert("projects".into(), Zeroizing::new(options.clone()));
    let mut doc = portable::capture(source, false).unwrap();
    assert!(portable::validate(&doc.data).is_ok());
    assert_eq!(
        doc.data.android_notebooks["phone"]["projects"].as_str(),
        options
    );
    let other = std::mem::take(doc.data.android_notebooks.get_mut("phone").unwrap());
    doc.data
        .android_notebooks
        .insert("termux".to_owned(), other);
    assert!(portable::validate(&doc.data).is_err());
    let before = read_file(&v.path).unwrap();
    assert!(review(&v, Destination::capture(&v).unwrap(), doc.data, 0, 0).is_err());
    assert_eq!(read_file(&v.path).unwrap(), before);
    assert!(!safety_path(&v).exists());
}

#[test]
fn reviewing_data_needs_no_staging_file() {
    let (dir, mut vault) = fixture();
    let absent = dir.path().join("absent");
    vault.path = absent.join("vault");
    let source = data();
    let proposal = seal_candidate(&vault, &source).unwrap();
    assert!(authenticated(&vault, &proposal).unwrap() == source);
    assert!(!absent.exists());
}
