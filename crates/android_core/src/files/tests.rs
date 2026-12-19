use super::*;
use bytes::Bytes;
use russh_sftp::protocol::{self, Handle, Name, Packet, Version};
use tokio::io::{AsyncReadExt, AsyncWriteExt};

// A synthetic, in-memory SFTP peer. No host, phone, filesystem or credentials are contacted.
pub(super) async fn peer(
    mut reply: impl FnMut(Packet) -> Packet + Send + 'static,
) -> RawSftpSession {
    peer_optional(move |packet| Some(reply(packet))).await
}

pub(super) async fn peer_optional(
    mut reply: impl FnMut(Packet) -> Option<Packet> + Send + 'static,
) -> RawSftpSession {
    let (client, mut server) = tokio::io::duplex(65536);
    tokio::spawn(async move {
        while let Ok(size) = server.read_u32().await {
            assert!((1..=262144).contains(&size));
            let mut body = vec![0; size as usize];
            server.read_exact(&mut body).await.unwrap();
            let packet = Packet::try_from(&mut Bytes::from(body)).unwrap();
            let response = match packet {
                Packet::Init(_) => Some(Version::new().into()),
                other => reply(other),
            };
            let Some(response) = response else { continue; };
            if server
                .write_all(&Bytes::try_from(response).unwrap())
                .await
                .is_err()
            {
                break;
            }
        }
    });
    init(client).await.unwrap()
}

pub(super) fn home(id: u32) -> Packet {
    Name {
        id,
        files: vec![protocol::File::dummy("/home/demo")],
    }
    .into()
}

pub(super) fn opened(id: u32) -> Packet {
    Handle {
        id,
        handle: b"fixture".to_vec().into(),
    }
    .into()
}

#[test]
fn rejects_ambiguous_components_without_using_a_shell() {
    for s in [
        "..",
        ".",
        " ",
        "a/b",
        "ab\\cd",
        "line\nnext",
        "\u{202e}div",
        "a\0b",
    ] {
        assert_eq!(child("/ok", s), Err(Invalid));
    }
    for p in ["", "etc", "//", "/srv/../etc", "/srv//path", "/tmp/"] {
        assert_eq!(child(p, "ok"), Err(Invalid));
    }
    assert_eq!(
        child("/", "name with $spaces; 'quote'").unwrap(),
        "/name with $spaces; 'quote'"
    );
    assert_eq!(child("/home/demo", &"é".repeat(128)), Err(Invalid));
}

#[tokio::test]
async fn real_packets_preserve_names_sort_and_mark_unsafe_rows() {
    let mut sent = false;
    let client = peer(move |packet| match packet {
        Packet::RealPath(r) => {
            assert_eq!(r.path.to_str().unwrap(), ".");
            home(r.id)
        }
        Packet::OpenDir(r) => opened(r.id),
        Packet::ReadDir(r) if !sent => {
            sent = true;
            let mut attrs = FileAttributes::empty();
            attrs.permissions = Some(0o100640);
            attrs.size = Some(42);
            Name {
                id: r.id,
                files: vec![
                    protocol::File::new("a b.txt", attrs),
                    protocol::File::dummy(".."),
                    protocol::File::dummy("docs"),
                    protocol::File::dummy("bad/name"),
                    protocol::File::dummy("docs"),
                    protocol::File::dummy(vec![0xff]),
                ],
            }
            .into()
        }
        Packet::ReadDir(r) => Packet::error(r.id, StatusCode::Eof),
        Packet::Close(r) => Packet::error(r.id, StatusCode::Ok),
        _ => panic!("unexpected request"),
    })
    .await;
    let view = list(&client, "").await.unwrap();
    assert!(view.partial);
    assert_eq!(view.path, "/home/demo");
    assert_eq!(view.entries.len(), 2);
    assert_eq!(view.entries[0].name, "docs");
    assert_eq!(view.entries[0].kind, EntryKind::Directory);
    assert_eq!(view.entries[1].name, "a b.txt");
    assert_eq!(view.entries[1].size, Some(42));
    assert_eq!(view.entries[1].permissions, Some(0o640));
    assert_eq!(view.entries[1].kind, EntryKind::File);
}

#[tokio::test]
async fn reopen_checks_the_exact_folder_before_opendir() {
    let moved = peer(|packet| match packet {
        Packet::RealPath(request) => {
            assert_eq!(request.path.to_str().unwrap(), "/srv/previous");
            home(request.id)
        }
        _ => panic!("changed folder must not be opened"),
    })
    .await;
    assert_eq!(reopen(&moved, "/srv/previous").await.unwrap_err(), Changed);
    assert_eq!(reopen(&moved, "").await.unwrap_err(), Invalid);

    let exact = peer(|packet| match packet {
        Packet::RealPath(request) => {
            assert_eq!(request.path.to_str().unwrap(), "/home/demo");
            home(request.id)
        }
        Packet::OpenDir(request) => {
            assert_eq!(request.path.to_str().unwrap(), "/home/demo");
            opened(request.id)
        }
        Packet::ReadDir(request) => Packet::error(request.id, StatusCode::Eof),
        Packet::Close(request) => Packet::error(request.id, StatusCode::Ok),
        _ => panic!("reopen is read-only"),
    })
    .await;
    let directory = reopen(&exact, "/home/demo").await.unwrap();
    assert_eq!(directory.path, "/home/demo");
    assert!(!directory.partial && directory.entries.is_empty());
}

#[tokio::test]
async fn refuses_moved_parents_and_permission_denials_before_creating() {
    let client = peer(|p| match p {
        Packet::RealPath(r) => home(r.id),
        Packet::Lstat(r) => Packet::error(r.id, StatusCode::PermissionDenied),
        _ => panic!("must not mutate"),
    })
    .await;
    assert_eq!(mkdir(&client, "/elsewhere", "new").await, Err(Changed));
    assert_eq!(mkdir(&client, "/home/demo", "new").await, Err(Permission));
}

#[tokio::test]
async fn creates_only_a_new_private_directory() {
    let client = peer(|p| match p {
        Packet::RealPath(r) => home(r.id),
        Packet::Lstat(r) => Packet::error(r.id, StatusCode::NoSuchFile),
        Packet::MkDir(r) => {
            assert_eq!(r.path.to_str().unwrap(), "/home/demo/project");
            assert_eq!(r.attrs.permissions, Some(0o700));
            Packet::error(r.id, StatusCode::Ok)
        }
        _ => panic!("unexpected request"),
    })
    .await;
    mkdir(&client, "/home/demo", "project").await.unwrap();
}
