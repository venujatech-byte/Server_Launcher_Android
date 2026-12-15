use super::*;
use crate::files::tests::{home, opened, peer};
use crate::files::transfer::tests::{attributes, attrs, download_source, file};
use russh_sftp::protocol::{Attrs, Packet};

const FOLDER: &str = "/home/demo";

#[test]
fn system_writes_and_known_authentication_material_are_protected() {
    for (folder, name) in [
        ("/home/demo/.ssh", "config"),
        ("/home/demo/.kube", "config"),
        (FOLDER, "authorized_keys"),
        (FOLDER, ".env.production"),
        (FOLDER, "private.PEM"),
        (FOLDER, ".server-launcher-original.part"),
        ("/etc", "shadow"),
    ] {
        for write in [true, false] {
            assert_eq!(reviewed_path(folder, name, write), Err(Protected));
        }
    }
    assert_eq!(reviewed_path("/etc", "os-release", true), Err(Protected));
    assert!(reviewed_path("/etc", "os-release", false).is_ok());
    assert!(reviewed_path("/srv/docs", "invoice with spaces.txt", true).is_ok());
    assert_eq!(reviewed_path(FOLDER, "../bad", true), Err(Invalid));
}

#[tokio::test]
async fn preview_requires_verified_eof_and_plain_bounded_text() {
    for (payload, valid) in [
        ("Welcome!\r\nΚαλημέρα\t".as_bytes().to_vec(), true),
        (vec![], true),
        (vec![b'x'; BLOCK], true),
        (vec![0xff], false),
        (vec![b'a', 0, b'b'], false),
        (b"\x1b[31m".to_vec(), false),
        ("a\u{202e}b".as_bytes().to_vec(), false),
    ] {
        let size = payload.len() as u64;
        let reply = text(
            download_source(size, payload.clone()).await,
            FOLDER.into(),
            file(size),
        )
        .await;
        if valid {
            assert_eq!(reply.unwrap().as_bytes(), payload);
        } else {
            assert_eq!(reply, Err(NotText));
        }
    }
    for size in [None, Some(BLOCK as u64 + 1)] {
        let mut entry = file(0);
        entry.size = size;
        assert_eq!(
            text(
                peer(|_| panic!("must not read")).await,
                FOLDER.into(),
                entry
            )
            .await,
            Err(NotText)
        );
    }
    assert_eq!(
        text(download_source(3, vec![b'x']).await, FOLDER.into(), file(3)).await,
        Err(Changed)
    );
}

#[tokio::test]
async fn move_never_replaces_or_retries_and_verifies_its_destination() {
    for (exists, original, observed, result) in [
        (true, 2, 2, Err(Exists)),
        (false, 8, 2, Err(Changed)),
        (false, 2, 1, Err(Changed)),
        (false, 2, 2, Ok(())),
    ] {
        let mut moved = false;
        let client = peer(move |packet| match packet {
            Packet::RealPath(r) => home(r.id),
            Packet::Lstat(r) if r.path.to_str().unwrap() == "/home/demo/source.bin" => {
                assert!(!moved);
                attrs(r.id, original)
            }
            Packet::Lstat(r) => {
                assert_eq!(r.path.to_str().unwrap(), "/home/demo/new name");
                if exists || moved {
                    attrs(r.id, observed)
                } else {
                    Packet::error(r.id, StatusCode::NoSuchFile)
                }
            }
            Packet::Rename(r) => {
                assert!(!exists && !moved && original == 2);
                assert_eq!(r.oldpath.to_str().unwrap(), "/home/demo/source.bin");
                assert_eq!(r.newpath.to_str().unwrap(), "/home/demo/new name");
                moved = true;
                Packet::error(r.id, StatusCode::Ok)
            }
            _ => panic!("unexpected packet"),
        })
        .await;
        assert_eq!(
            move_file(&client, FOLDER, &file(2), FOLDER, "new name").await,
            result
        );
    }
}

#[tokio::test]
async fn never_follows_a_link_or_grants_additional_permissions() {
    let no_io = || peer(|_| panic!("mutation must fail before request"));
    for mode in [0o600, 0o700, 0o666, 0o200, 0o4600, 0o1777] {
        assert_eq!(
            restrict(no_io().await, FOLDER.into(), file(1), mode).await,
            Err(Protected)
        );
    }
    let mut regular = file(1);
    regular.permissions = Some(0o4600);
    assert_eq!(
        move_file(&no_io().await, FOLDER, &regular, FOLDER, "other").await,
        Err(Protected)
    );
    regular.kind = EntryKind::Link;
    assert_eq!(
        move_file(&no_io().await, FOLDER, &regular, FOLDER, "other").await,
        Err(Invalid)
    );
    let client = peer(|p| match p {
        Packet::RealPath(r) => home(r.id),
        Packet::Lstat(r) => {
            let mut attrs = attributes(1);
            attrs.permissions = Some(0o120600);
            Attrs { id: r.id, attrs }.into()
        }
        _ => panic!("changed link must not be opened"),
    })
    .await;
    assert_eq!(
        restrict(client, FOLDER.into(), file(1), 0o400).await,
        Err(Changed)
    );
}

#[tokio::test]
async fn restrict_uses_only_held_handle_and_checks_the_server_receipt() {
    for apply in [true, false] {
        let mut set = false;
        let client = peer(move |p| match p {
            Packet::RealPath(r) => home(r.id),
            Packet::Lstat(r) => attrs(r.id, 5),
            Packet::Open(r) => {
                assert_eq!(r.pflags.bits(), OpenFlags::READ.bits());
                opened(r.id)
            }
            Packet::Fstat(r) => {
                let mut attrs = attributes(5);
                if set && apply {
                    attrs.permissions = Some(0o100400);
                }
                Attrs { id: r.id, attrs }.into()
            }
            Packet::FSetStat(r) => {
                assert!(!set);
                assert_eq!(r.attrs.permissions, Some(0o400));
                assert!(r.attrs.uid.is_none() && r.attrs.gid.is_none() && r.attrs.size.is_none());
                set = true;
                Packet::error(r.id, StatusCode::Ok)
            }
            Packet::Close(r) => Packet::error(r.id, StatusCode::Ok),
            _ => panic!("no read, write or path SETSTAT allowed"),
        })
        .await;
        assert_eq!(
            restrict(client, FOLDER.into(), file(5), 0o400).await,
            if apply { Ok(()) } else { Err(Changed) }
        );
    }
}
