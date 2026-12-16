mod images;
mod outgoing;

use super::*;
use crate::{
    desktop::{Controls, DesktopViewer, Route, Size},
    rdp::{RdpSecurity, options, screen},
};
use ironrdp::{
    cliprdr::pdu::{ClipboardPdu as Pdu, FormatList, FormatListResponse},
    core::{decode as parse, encode_vec},
    pdu::{
        mcs::{SendDataIndication, SendDataRequest},
        x224::X224,
    },
    session::ActiveStageBuilder,
};
use ironrdp_tokio::TokioFramed;
use tokio::io::{self, AsyncReadExt, AsyncWriteExt, DuplexStream};

// In-memory MCS packets exercise the negotiated static channel and frame owner.
fn fixture() -> (Arc<DesktopViewer>, DuplexStream) {
    fixture_with(Clipboard::new(false))
}

fn fixture_with(mailbox: Arc<Clipboard>) -> (Arc<DesktopViewer>, DuplexStream) {
    fixture_owner(mailbox, Controls::Keys, None)
}

fn fixture_owner(
    mailbox: Arc<Clipboard>,
    controls: Controls,
    offer_account: Option<(String, u32)>,
) -> (Arc<DesktopViewer>, DuplexStream) {
    let mut connector = ClientConnector::new(
        options::config(Size(800, 600), RdpSecurity::Nla, false),
        ([127, 0, 0, 1], 0).into(),
    );
    assert!(
        connector
            .static_channels
            .get_by_type::<CliprdrClient>()
            .is_none()
    );
    attach(&mut connector, mailbox.clone());
    let channel_type = if mailbox.images || mailbox.image_offer_mode() {
        std::any::TypeId::of::<image_channel::Channel>()
    } else {
        std::any::TypeId::of::<CliprdrClient>()
    };
    connector
        .static_channels
        .attach_channel_id(channel_type, 1004);
    let wrapped = image_channel_id(&connector.static_channels);
    assert_eq!(
        wrapped,
        (mailbox.images || mailbox.image_offer_mode()).then_some(1004)
    );
    let images = wrapped.filter(|_| mailbox.images);
    let stage = ActiveStageBuilder {
        static_channels: connector.static_channels,
        user_channel_id: 1001,
        io_channel_id: 1003,
        message_channel_id: None,
        share_id: 1,
        compression_type: None,
        enable_server_pointer: false,
        pointer_software_rendering: false,
    }
    .build();
    let (stream, peer) = io::duplex(8192);
    let route = Route::new(Arc::new(|| true));
    let framed = TokioFramed::new(route.guard(stream));
    let size = Size(8, 8);
    let viewer = route
        .run(
            size,
            controls,
            Some(mailbox),
            None,
            std::future::pending(),
            move |requests| {
                screen::serve(framed, stage, size, 1003, images, offer_account, requests)
            },
        )
        .unwrap();
    (viewer, peer)
}

async fn send(peer: &mut DuplexStream, pdu: Pdu<'_>) {
    let payload = encode_vec(&pdu).unwrap();
    let mut chunk = Vec::from((payload.len() as u32).to_le_bytes());
    chunk.extend(3_u32.to_le_bytes()); // FIRST | LAST
    chunk.extend(payload);
    let data = encode_vec(&X224(SendDataIndication {
        initiator_id: 1001,
        channel_id: 1004,
        user_data: chunk.into(),
    }))
    .unwrap();
    peer.write_all(&data).await.unwrap();
}

async fn receive(peer: &mut DuplexStream) -> Vec<u8> {
    receive_chunk(peer).await[8..].to_vec()
}

async fn receive_chunk(peer: &mut DuplexStream) -> Vec<u8> {
    let mut header = [0; 4];
    peer.read_exact(&mut header).await.unwrap();
    let mut frame = header.to_vec();
    frame.resize(u16::from_be_bytes([header[2], header[3]]).into(), 0);
    peer.read_exact(&mut frame[4..]).await.unwrap();
    let packet = parse::<X224<SendDataRequest>>(&frame).unwrap().0;
    assert_eq!(packet.channel_id, 1004);
    packet.user_data.into_owned()
}

#[tokio::test]
async fn negotiated_clipboard_starts_empty_then_serves_and_fetches_once() {
    tokio::time::timeout(Duration::from_secs(12), exchange())
        .await
        .unwrap();
}

async fn exchange() {
    let (viewer, mut peer) = fixture();
    assert!(!viewer.clipboard_available());
    send(&mut peer, Pdu::MonitorReady).await;
    send(&mut peer, Pdu::FormatListResponse(FormatListResponse::Ok)).await;
    viewer.clone().next_frame().await.unwrap();
    assert!(viewer.clipboard_available());
    assert!(!viewer.typing_available()); // No Unicode input keys required.
    assert!(matches!(
        parse::<Pdu>(&receive(&mut peer).await).unwrap(),
        Pdu::Capabilities(_)
    ));
    assert!(matches!(
        parse::<Pdu>(&receive(&mut peer).await).unwrap(),
        Pdu::TemporaryDirectory(_)
    ));
    assert!(matches!(parse::<Pdu>(&receive(&mut peer).await).unwrap(),
        Pdu::FormatList(f) if f.get_formats(true).unwrap().is_empty()));

    send(&mut peer, Pdu::FormatListResponse(FormatListResponse::Ok)).await;
    for _ in 0..2 {
        send(
            &mut peer,
            Pdu::FormatDataRequest(FormatDataRequest { format: TEXT }),
        )
        .await;
    }
    let (offered, frame) = tokio::join!(biased;
        viewer.clone().send_clipboard_text("sample".as_bytes().to_vec()),
        viewer.clone().next_frame()
    );
    assert!(offered.unwrap() && frame.unwrap().is_empty());
    let only_text = [ClipboardFormat::new(TEXT)];
    assert!(matches!(parse::<Pdu>(&receive(&mut peer).await).unwrap(),
        Pdu::FormatList(f) if f.get_formats(true).unwrap() == only_text));
    assert!(matches!(parse::<Pdu>(&receive(&mut peer).await).unwrap(),
        Pdu::FormatDataResponse(p) if p.to_unicode_string().unwrap() == "sample"));
    assert!(
        matches!(parse::<Pdu>(&receive(&mut peer).await).unwrap(), Pdu::FormatDataResponse(p) if p.is_error())
    );

    send(
        &mut peer,
        Pdu::FormatList(FormatList::new_unicode(&only_text, true).unwrap()),
    )
    .await;
    viewer.clone().next_frame().await.unwrap();
    assert!(matches!(
        parse::<Pdu>(&receive(&mut peer).await).unwrap(),
        Pdu::FormatListResponse(FormatListResponse::Ok)
    ));
    send(
        &mut peer,
        Pdu::FormatDataResponse(OwnedFormatDataResponse::new_unicode_string("界😀")),
    )
    .await;
    let (received, frame) = tokio::join!(biased;
        viewer.clone().receive_clipboard_text(),
        viewer.clone().next_frame()
    );
    assert_eq!(received.unwrap().unwrap(), "界😀".as_bytes());
    assert!(frame.unwrap().is_empty());
    assert!(
        matches!(parse::<Pdu>(&receive(&mut peer).await).unwrap(), Pdu::FormatDataRequest(r) if r.format == TEXT)
    );
    viewer.disconnect();
}

#[test]
fn never_import_hidden_unterminated_or_malformed_text() {
    for value in ["", "A\nB", "A\0B", "x\u{202e}z", &"X".repeat(4097)] {
        assert!(decode(OwnedFormatDataResponse::new_unicode_string(value)).is_none());
    }
    for raw in [vec![b'A', 0], vec![b'A', 0, 0], vec![0, 0xd8, 0, 0]] {
        assert!(decode(OwnedFormatDataResponse::new_data(raw)).is_none());
    }
}

#[test]
fn changed_owner_drains_old_response_and_expired_offer_cannot_be_read() {
    let mut connector = ClientConnector::new(
        options::config(Size(800, 600), RdpSecurity::Nla, false),
        ([127, 0, 0, 1], 0).into(),
    );
    attach(&mut connector, Clipboard::new(true));
    let state = connector
        .static_channels
        .get_by_type_mut::<CliprdrClient>()
        .unwrap()
        .channel_processor_downcast_mut::<CliprdrClient>()
        .unwrap()
        .downcast_backend_mut::<Backend>()
        .unwrap();
    let (send, mut reply) = oneshot::channel();
    state.receiving = Some(ReceiptState::Active(send));
    let advertised = [ClipboardFormat::new(TEXT)];
    state.on_remote_copy(&advertised);
    assert!(reply.try_recv().unwrap().is_none());
    assert!(matches!(state.receiving, Some(ReceiptState::Drain)));
    state.on_remote_copy(&advertised);
    assert!(matches!(state.receiving, Some(ReceiptState::Drain)));
    state.on_format_data_response(OwnedFormatDataResponse::new_unicode_string("earlier"));
    assert!(state.receiving.is_none());

    state.offer = Some(Offer {
        payload: Payload::Text(Zeroizing::new("expired".into())),
        expires: Instant::now(),
    });
    state.on_format_data_request(FormatDataRequest { format: TEXT });
    assert!(matches!(state.reply.take(), Some(Reply::Pdu(pdu)) if pdu.is_error()));
    assert!(state.offer.is_none());
}
