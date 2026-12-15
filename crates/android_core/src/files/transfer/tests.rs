use super::*;
use crate::files::tests::{home, opened, peer};
use russh_sftp::protocol::{Attrs, Data, Packet};
use std::sync::Mutex as StdMutex;

pub(super) fn attributes(size: u64) -> FileAttributes {
    let mut attrs = FileAttributes::empty();
    attrs.permissions = Some(0o100600);
    attrs.size = Some(size);
    attrs
}

pub(super) fn attrs(id: u32, size: u64) -> Packet {
    Attrs {
        id,
        attrs: attributes(size),
    }
    .into()
}

pub(super) async fn download_source(size: u64, content: Vec<u8>) -> RawSftpSession {
    peer(move |packet| match packet {
        Packet::RealPath(r) => home(r.id),
        Packet::Lstat(r) => attrs(r.id, size),
        Packet::Open(r) => {
            assert_eq!(r.filename.to_str().unwrap(), "/home/demo/source.bin");
            assert_eq!(r.pflags.bits(), OpenFlags::READ.bits());
            opened(r.id)
        }
        Packet::Fstat(r) => attrs(r.id, size),
        Packet::Read(r) if r.offset < content.len() as u64 => {
            let offset = r.offset as usize;
            let end = content.len().min(offset + r.len as usize);
            Data {
                id: r.id,
                data: content[offset..end].to_vec(),
            }
            .into()
        }
        Packet::Read(r) => Packet::error(r.id, StatusCode::Eof),
        Packet::Close(r) => Packet::error(r.id, StatusCode::Ok),
        _ => panic!("unexpected download packet"),
    })
    .await
}

pub(super) fn file(size: u64) -> RemoteEntry {
    RemoteEntry::new("source.bin".into(), &attributes(size))
}

#[tokio::test]
async fn blocks_are_bounded_and_eof_is_verified() {
    let bytes = vec![0xff; BLOCK + 3];
    let size = bytes.len() as u64;
    let mut transfer = Transfer::download(
        download_source(size, bytes).await,
        "/home/demo".into(),
        file(size),
    )
    .await
    .unwrap();
    assert_eq!(transfer.next().await.unwrap(), vec![0xff; BLOCK]);
    assert_eq!(transfer.next().await.unwrap(), vec![0xff; 3]);
    assert!(transfer.next().await.unwrap().is_empty());
}

#[tokio::test]
async fn stale_metadata_short_reads_and_links_are_not_success() {
    let mut transfer = Transfer::download(
        download_source(4, vec![1, 2]).await,
        "/home/demo".into(),
        file(4),
    )
    .await
    .unwrap();
    assert_eq!(transfer.next().await.unwrap(), vec![1, 2]);
    assert_eq!(transfer.next().await, Err(Changed));
    let stale = Transfer::download(
        download_source(8, vec![]).await,
        "/home/demo".into(),
        file(4),
    )
    .await;
    assert!(matches!(stale, Err(Changed)));
    let mut link = file(4);
    link.kind = EntryKind::Link;
    let invalid =
        Transfer::download(download_source(4, vec![]).await, "/home/demo".into(), link).await;
    assert!(matches!(invalid, Err(Invalid)));
}

#[derive(Default)]
struct Effects {
    installed: bool,
    discarded: bool,
    name: String,
    data: Vec<u8>,
}

async fn upload_target(exists_at: usize) -> (RawSftpSession, Arc<StdMutex<Effects>>) {
    let effects = Arc::new(StdMutex::new(Effects::default()));
    let store = effects.clone();
    let mut checks = 0;
    let client = peer(move |packet| {
        let mut record = store.lock().unwrap();
        match packet {
            Packet::RealPath(r) => home(r.id),
            Packet::Lstat(r) if r.path.to_str().unwrap() == "/home/demo/dest.bin" => {
                checks += 1;
                if checks == exists_at {
                    attrs(r.id, 5)
                } else {
                    Packet::error(r.id, StatusCode::NoSuchFile)
                }
            }
            Packet::Lstat(r) => {
                assert_eq!(r.path.to_str().unwrap(), record.name);
                attrs(r.id, record.data.len() as u64)
            }
            Packet::Open(r) => {
                assert_eq!(
                    r.pflags.bits(),
                    (OpenFlags::CREATE | OpenFlags::WRITE | OpenFlags::EXCLUDE).bits()
                );
                assert_eq!(r.attrs.permissions, Some(0o600));
                record.name = r.filename.into_string().unwrap();
                assert!(
                    record.name.starts_with("/home/demo/.server-launcher-")
                        && record.name.ends_with(".part")
                );
                opened(r.id)
            }
            Packet::Fstat(r) => attrs(r.id, record.data.len() as u64),
            Packet::Write(r) => {
                assert_eq!(r.offset, record.data.len() as u64);
                record.data.extend(r.data);
                Packet::error(r.id, StatusCode::Ok)
            }
            Packet::Rename(r) => {
                assert_eq!(r.oldpath.to_str().unwrap(), record.name);
                assert_eq!(r.newpath.to_str().unwrap(), "/home/demo/dest.bin");
                assert_eq!(checks, 2);
                record.installed = true;
                Packet::error(r.id, StatusCode::Ok)
            }
            Packet::Remove(r) => {
                assert_eq!(r.filename.to_str().unwrap(), record.name);
                record.discarded = true;
                Packet::error(r.id, StatusCode::Ok)
            }
            Packet::Close(r) => Packet::error(r.id, StatusCode::Ok),
            _ => panic!("unexpected upload packet"),
        }
    })
    .await;
    (client, effects)
}

async fn new_upload(
    exists_at: usize,
    size: Option<u64>,
) -> (Result<Transfer>, Arc<StdMutex<Effects>>) {
    let (client, effects) = upload_target(exists_at).await;
    let transfer = Transfer::upload(client, "/home/demo".into(), "dest.bin", size).await;
    (transfer, effects)
}

#[tokio::test]
async fn publish_requires_all_bytes_and_explicit_finish() {
    let (transfer, effects) = new_upload(0, Some(3)).await;
    let mut transfer = transfer.unwrap();
    transfer.push(vec![1]).await.unwrap();
    transfer.push(vec![0, 0xff]).await.unwrap();
    assert!(!effects.lock().unwrap().installed);
    transfer.finish(true).await.unwrap();
    let record = effects.lock().unwrap();
    assert_eq!(record.data, vec![1, 0, 0xff]);
    assert!(record.installed && !record.discarded);
}

#[tokio::test]
async fn cancellation_short_input_and_oversize_blocks_cannot_publish() {
    let (transfer, effects) = new_upload(0, Some(3)).await;
    let mut transfer = transfer.unwrap();
    transfer.push(vec![1, 2]).await.unwrap();
    assert_eq!(transfer.finish(true).await, Err(Changed));
    assert!(effects.lock().unwrap().discarded);
    let (transfer, effects) = new_upload(0, None).await;
    let mut transfer = transfer.unwrap();
    transfer.push(vec![1, 2]).await.unwrap();
    transfer.finish(false).await.unwrap();
    assert!(effects.lock().unwrap().discarded);
    let (transfer, effects) = new_upload(0, None).await;
    let mut transfer = transfer.unwrap();
    assert_eq!(transfer.push(vec![0; BLOCK + 1]).await, Err(Invalid));
    assert_eq!(transfer.finish(true).await, Err(Changed));
    assert!(!effects.lock().unwrap().installed);
}

#[tokio::test]
async fn existing_or_racing_destinations_are_not_overwritten() {
    let (existing, effects) = new_upload(1, Some(0)).await;
    assert!(matches!(existing, Err(Exists)));
    assert!(effects.lock().unwrap().name.is_empty());
    let (racing, effects) = new_upload(2, Some(0)).await;
    assert_eq!(racing.unwrap().finish(true).await, Err(Exists));
    assert!(!effects.lock().unwrap().installed);
}
