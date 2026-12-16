//! Ordinary encoded static-channel traffic between IronRDP's in-memory test
//! peer and the actual snapshot channel. No account, socket or filesystem.
use super::*;
use crate::rdp::{RdpSecurity, Size, options};
use ironrdp::{
    core::{ReadCursor, decode},
    rdpdr::{
        pdu::{PacketId, SharedHeader},
        server::{NoopRdpdrServerBackend, RdpdrServer},
    },
    svc::SvcProcessor,
};

fn pass(to: &mut impl SvcProcessor, messages: Vec<SvcMessage>) -> Vec<SvcMessage> {
    let mut replies = Vec::new();
    for message in messages {
        let pdu = message.encode_unframed_pdu().unwrap();
        replies.extend(to.process(&pdu).unwrap());
    }
    replies
}

fn one(messages: &[SvcMessage]) -> Vec<u8> {
    assert_eq!(messages.len(), 1);
    messages[0].encode_unframed_pdu().unwrap()
}

fn negotiate(client: &mut Rdpdr) -> RdpdrServer {
    let mut peer = RdpdrServer::new(Box::new(NoopRdpdrServerBackend));
    let hello = pass(client, peer.start().unwrap());
    let settings = pass(&mut peer, hello);
    let capabilities = pass(client, settings);
    let logon = pass(&mut peer, capabilities);
    assert!(matches!(
        decode::<RdpdrPdu>(&one(&logon)).unwrap(),
        RdpdrPdu::UserLoggedon
    ));
    // Before that event reaches the client, even a read cannot return data.
    assert!(pass(client, peer.drive_read(DRIVE, 1, 4, 0).unwrap()).is_empty());
    let devices = pass(client, logon);
    let RdpdrPdu::ClientDeviceListAnnounce(list) = decode(&one(&devices)).unwrap() else {
        panic!()
    };
    assert_eq!(list.device_list.len(), 1);
    assert_eq!(list.device_list[0].device_id(), DRIVE);
    let confirm = pass(&mut peer, devices);
    let RdpdrPdu::ServerDeviceAnnounceResponse(ack) = decode(&one(&confirm)).unwrap() else {
        panic!()
    };
    assert_eq!(ack.result_code, NtStatus::SUCCESS);
    assert!(pass(client, confirm).is_empty());
    peer
}

fn completion(peer: &mut RdpdrServer, replies: Vec<SvcMessage>, major: MajorFunction) -> RdpdrPdu {
    let bytes = one(&replies);
    assert!(pass(peer, replies).is_empty());
    let mut cursor = ReadCursor::new(&bytes);
    assert_eq!(
        SharedHeader::decode(&mut cursor).unwrap().packet_id,
        PacketId::CoreDeviceIoCompletion
    );
    let reply = DeviceIoResponse::decode(&mut cursor).unwrap();
    RdpdrPdu::decode_io_completion(major, 0.into(), None, None, reply, &mut cursor).unwrap()
}

#[test]
fn channel_waits_for_logon_serves_exact_range_and_forgets_old_handles() {
    let mut connector = ClientConnector::new(
        options::config(Size(800, 600), RdpSecurity::Nla, false),
        ([127, 0, 0, 1], 0).into(),
    );
    attach(
        &mut connector,
        Zeroizing::new(b"0123456789".to_vec()),
        false,
    );
    let client = connector
        .static_channels
        .get_by_type_mut::<Rdpdr>()
        .unwrap()
        .channel_processor_downcast_mut::<Rdpdr>()
        .unwrap();

    let mut peer = negotiate(client);
    let open = peer
        .drive_create(
            DRIVE,
            "\\Shared.bin",
            DesiredAccess::GENERIC_READ,
            CreateDisposition::FILE_OPEN,
            CreateOptions::empty(),
        )
        .unwrap();
    let RdpdrPdu::DeviceCreateResponse(created) =
        completion(&mut peer, pass(client, open), MajorFunction::Create)
    else {
        panic!()
    };
    assert_eq!(created.device_io_reply.io_status, NtStatus::SUCCESS);
    let read = |peer: &mut RdpdrServer, client: &mut Rdpdr| {
        let request = peer.drive_read(DRIVE, created.file_id, 4, 3).unwrap();
        let RdpdrPdu::DeviceReadResponse(reply) =
            completion(peer, pass(client, request), MajorFunction::Read)
        else {
            panic!()
        };
        reply
    };
    let reply = read(&mut peer, client);
    assert_eq!(reply.device_io_reply.io_status, NtStatus::SUCCESS);
    assert_eq!(reply.read_data, b"3456");

    // A fresh Server Announce resets the existing client channel.
    let mut next = negotiate(client);
    let stale = read(&mut next, client);
    assert_eq!(stale.device_io_reply.io_status, NtStatus::INVALID_HANDLE);
    assert!(stale.read_data.is_empty());
}
