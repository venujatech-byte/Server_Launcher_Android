use super::*;
use std::os::unix::fs::symlink;

const PASSWORD: &[u8] = b"synthetic vault passphrase";
const NEW: &[u8] = b"synthetic replacement passphrase";
const CODE: &[u8] = b"00001111222233334444555566667777";

fn fixture() -> (tempfile::TempDir, Vault, Vault, Key) {
    let root = tempfile::tempdir().unwrap();
    let mut old = Vault {
        path: root.path().join("vault"),
        header: [4; HEADER],
        key: Zeroizing::new([5; 32]),
    };
    old.header[..4].copy_from_slice(MAGIC);
    let mut next = Vault {
        path: old.path.clone(),
        header: [6; HEADER],
        key: Zeroizing::new([7; 32]),
    };
    next.header[..4].copy_from_slice(PROTECTED);
    let data: Data = serde_json::from_str(
        r#"{"format_version":2,"hosts":[],"active":"phone","unknown":{"n":17}}"#,
    )
    .unwrap();
    old.write(&data).unwrap();
    (root, old, next, Zeroizing::new([8; 32]))
}

#[test]
fn never_bypasses_missing_or_damaged_protection() {
    let (root, old, _, _) = fixture();
    let path = &old.path;
    assert!(!enabled_at(path).unwrap());
    let dir = directory(path);
    let alien = root.path().join("other");
    fs::create_dir(&alien).unwrap();
    symlink(&alien, &dir).unwrap();
    assert!(enabled_at(path).is_err());
    fs::remove_file(&dir).unwrap();
    fs::create_dir(&dir).unwrap();
    assert!(enabled_at(path).is_err());
    fs::remove_dir(&dir).unwrap();
    fs::write(path, PROTECTED).unwrap();
    assert!(enabled_at(path).is_err());
    fs::remove_file(path).unwrap();
    assert!(!enabled_at(path).unwrap());
    fs::create_dir(path.with_extension("history")).unwrap();
    assert!(enabled_at(path).is_err());
}

#[test]
fn recovery_is_full_length_and_requires_a_device_gate() {
    let a = slots::generate().unwrap();
    let b = slots::generate().unwrap();
    assert_ne!(a, b);
    assert_eq!(slots::normalize(&a).unwrap(), a);
    assert_eq!(
        &slots::normalize(b"0000-1111 2222-3333-4444-5555-6666-7777").unwrap()[..],
        CODE
    );
    assert!(slots::normalize(b"bad").is_err());
    assert!(slots::normalize(b"0000-1111-2222-3333-4444-5555-6666-ZZZZ").is_err());
    assert!(slots::fresh().is_err());
}

#[test]
fn factors_are_independent_device_bound_and_jointly_authenticated() {
    let (_root, _, v, secret) = fixture();
    let initial = Slots::create(&v, &secret, PASSWORD, CODE).unwrap();
    assert!(!initial.0.windows(CODE.len()).any(|w| w == CODE));
    assert!(!initial.0.windows(PASSWORD.len()).any(|w| w == PASSWORD));
    let mut changed = initial.clone();
    changed.wrap(&v, &secret, Factor::Password, NEW).unwrap();
    assert!(
        changed
            .open(&v.header, &secret, Factor::Password, PASSWORD)
            .is_err()
    );
    assert_eq!(
        changed
            .open(&v.header, &secret, Factor::Password, NEW)
            .unwrap(),
        v.key
    );
    assert_eq!(
        changed
            .open(&v.header, &secret, Factor::Recovery, CODE)
            .unwrap(),
        v.key
    );
    assert!(
        changed
            .open(&v.header, &Zeroizing::new([0; 32]), Factor::Recovery, CODE)
            .is_err()
    );
    let mut tampered = changed.clone();
    tampered.0[11] ^= 1;
    assert!(
        tampered
            .open(&v.header, &secret, Factor::Recovery, CODE)
            .is_err()
    );
    for i in [0, 4, 44, 92, 179, 180, 204, 219] {
        let mut bad = changed.clone();
        bad.0[i] ^= 1;
        assert!(bad.authenticate(&v.header, &v.key).is_err());
    }
    assert!(Slots::parse(&changed.0[..219]).is_err());
}

#[test]
fn activation_refuses_corrupt_rollback_and_keeps_old_state_until_atomic_promotion() {
    let (_root, old, mut next, secret) = fixture();
    let slots = Slots::create(&next, &secret, PASSWORD, CODE).unwrap();
    let raw = read_file(&old.path).unwrap();
    let rollback = old.path.with_extension("pre-restore");
    let copy = || Vault {
        path: next.path.clone(),
        header: next.header,
        key: next.key.clone(),
    };
    fs::write(&rollback, b"malformed rollback").unwrap();
    assert!(activate(&old, &raw, slots.clone(), copy()).is_err());
    assert_eq!(read_file(&old.path).unwrap(), raw);
    assert!(!exists(&directory(&old.path)).unwrap());
    fs::write(&rollback, &raw).unwrap();
    let hist = old.path.with_extension("history");
    fs::create_dir(&hist).unwrap();
    let unrelated = hist.join("manual");
    fs::write(&unrelated, b"keep").unwrap();
    let daily = hist.join("auto-123.slah");
    symlink(&unrelated, &daily).unwrap();
    assert!(activate(&old, &raw, slots.clone(), copy()).is_err());
    assert_eq!(read_file(&old.path).unwrap(), raw);
    fs::remove_file(&daily).unwrap();
    assert_eq!(
        activate(&old, &raw, slots.clone(), copy()).unwrap(),
        ProtectionStatus::Updated
    );
    let installed = Snapshot::protected(&old.path).unwrap();
    next.path = installed.path.clone();
    assert_eq!(next.read().unwrap().extra["unknown"]["n"], 17);
    assert!(old.read().is_err());
    assert!(enabled_at(&old.path).unwrap());
    assert!(old.decode(&installed.raw).is_err());
    let migrated = read_file(&next.path.with_extension("pre-restore")).unwrap();
    assert_ne!(migrated, raw);
    authenticated(&next, &migrated).unwrap();
    assert!(old.decode(&migrated).is_err());
    assert_eq!(read_file(&rollback).unwrap(), raw);
    assert_eq!(read_file(&unrelated).unwrap(), b"keep");
    // Interrupted marker cleanup or restoring only a stale SLA1 file cannot reopen SLA1.
    fs::write(&old.path, &raw).unwrap();
    assert!(enabled_at(&old.path).unwrap());
    fs::remove_file(next.path.with_file_name("slots")).unwrap();
    assert!(enabled_at(&old.path).is_err());
}
