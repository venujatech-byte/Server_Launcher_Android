use super::*;
use crate::rdp::SVC_LIMIT;
use ironrdp::{
    cliprdr::pdu::{Capabilities, ClipboardProtocolVersion},
    rdpdr::Rdpdr,
    rdpsnd::client::Rdpsnd,
};
use std::sync::atomic::{AtomicBool, Ordering};

mod progress;

const CHUNK: usize = 1600;

fn fragment(total: usize, flags: u32, body: &[u8]) -> Vec<u8> {
    let mut packet = u32::try_from(total).unwrap().to_le_bytes().to_vec();
    packet.extend(flags.to_le_bytes());
    packet.extend(body);
    packet
}

async fn send_fragmented(peer: &mut DuplexStream, pdu: Pdu<'_>) {
    let bytes = encode_vec(&pdu).unwrap();
    let chunks = bytes.chunks(CHUNK);
    let count = chunks.len();
    for (index, data) in chunks.enumerate() {
        let flags = 0x10 | u32::from(index == 0) | (u32::from(index + 1 == count) << 1);
        send_part(peer, bytes.len(), flags, data).await;
    }
}

async fn send_part(peer: &mut DuplexStream, total: usize, flags: u32, data: &[u8]) {
    let user_data = fragment(total, flags, data);
    let wire = encode_vec(&X224(SendDataIndication {
        initiator_id: 1001,
        channel_id: 1004,
        user_data: user_data.into(),
    }))
    .unwrap();
    peer.write_all(&wire).await.unwrap();
}

fn swatch(width: u16, height: u16) -> Vec<u8> {
    let mut dib = image::TOP_DOWN[..40].to_vec();
    dib[4..8].copy_from_slice(&i32::from(width).to_le_bytes());
    dib[8..12].copy_from_slice(&(-i32::from(height)).to_le_bytes());
    let pixels = usize::from(width) * usize::from(height);
    dib[20..24].copy_from_slice(&u32::try_from(pixels * 4).unwrap().to_le_bytes());
    for _ in 0..pixels {
        dib.extend([17, 29, 231, 0]);
    }
    dib
}

async fn ready(viewer: &Arc<DesktopViewer>, peer: &mut DuplexStream) {
    send(
        peer,
        Pdu::Capabilities(Capabilities::new(
            ClipboardProtocolVersion::V2,
            Flags::USE_LONG_FORMAT_NAMES,
        )),
    )
    .await;
    send(peer, Pdu::MonitorReady).await;
    send(peer, Pdu::FormatListResponse(FormatListResponse::Ok)).await;
    viewer.clone().next_frame().await.unwrap();
    assert!(matches!(parse::<Pdu>(&receive(peer).await).unwrap(),
        Pdu::Capabilities(caps) if caps.flags() == Flags::USE_LONG_FORMAT_NAMES));
    assert!(matches!(
        parse::<Pdu>(&receive(peer).await).unwrap(),
        Pdu::TemporaryDirectory(_)
    ));
    assert!(matches!(parse::<Pdu>(&receive(peer).await).unwrap(),
        Pdu::FormatList(list) if list.get_formats(true).unwrap().is_empty()));
}

async fn advertise(
    viewer: &Arc<DesktopViewer>,
    peer: &mut DuplexStream,
    formats: &[ClipboardFormat],
) {
    send(
        peer,
        Pdu::FormatList(FormatList::new_unicode(formats, true).unwrap()),
    )
    .await;
    viewer.clone().next_frame().await.unwrap();
    assert!(matches!(
        parse::<Pdu>(&receive(peer).await).unwrap(),
        Pdu::FormatListResponse(FormatListResponse::Ok)
    ));
}

async fn fetch(viewer: &Arc<DesktopViewer>, peer: &mut DuplexStream, width: u16, height: u16) {
    let completed = AtomicBool::new(false);
    let receive_image = async {
        let item = viewer
            .clone()
            .receive_clipboard_image(None)
            .await
            .unwrap()
            .unwrap();
        completed.store(true, Ordering::Release);
        assert_eq!((item.width, item.height), (width, height));
        assert_eq!(
            item.bgra.len(),
            usize::from(width) * usize::from(height) * 4
        );
        assert!(
            item.bgra
                .as_chunks::<4>()
                .0
                .iter()
                .all(|p| *p == [17, 29, 231, 255])
        );
    };
    let frames = async {
        while !completed.load(Ordering::Acquire) {
            assert!(viewer.clone().next_frame().await.unwrap().is_empty());
        }
    };
    let remote = async {
        assert!(matches!(parse::<Pdu>(&receive(peer).await).unwrap(),
            Pdu::FormatDataRequest(req) if req.format == DIB));
        assert!(matches!(
            viewer.clone().receive_clipboard_image(None).await,
            Err(Failed)
        ));
        let dib = swatch(width, height);
        send_fragmented(
            peer,
            Pdu::FormatDataResponse(FormatDataResponse::new_data(dib.as_slice())),
        )
        .await;
    };
    tokio::join!(biased; receive_image, frames, remote);
}

#[tokio::test]
async fn approved_rdp_owner_requests_and_reassembles_two_bounded_images() {
    tokio::time::timeout(Duration::from_secs(15), async {
        let (viewer, mut peer) = fixture_with(Clipboard::rdp(false, true));
        assert!(!viewer.image_preview_available());
        ready(&viewer, &mut peer).await;
        assert!(viewer.image_preview_available());
        assert!(!viewer.clipboard_available());
        assert!(
            viewer
                .clone()
                .receive_clipboard_text()
                .await
                .unwrap()
                .is_none()
        );
        assert!(
            !viewer
                .clone()
                .send_clipboard_text(b"fixture".to_vec())
                .await
                .unwrap()
        );
        let duplicate = [ClipboardFormat::new(DIB), ClipboardFormat::new(DIB)];
        advertise(&viewer, &mut peer, &duplicate).await;
        let (none, frame) = tokio::join!(biased;
            viewer.clone().receive_clipboard_image(None), viewer.clone().next_frame());
        assert!(none.unwrap().is_none() && frame.unwrap().is_empty());
        advertise(&viewer, &mut peer, &[ClipboardFormat::new(DIB)]).await;
        fetch(&viewer, &mut peer, 96, 96).await;
        fetch(&viewer, &mut peer, 640, 480).await;
        viewer.disconnect();
        assert!(!viewer.image_preview_available());
    })
    .await
    .unwrap();
}

#[test]
fn exact_image_admission_does_not_expand_text_audio_drive_or_unsolicited_messages() {
    let config = options::config(Size(800, 600), RdpSecurity::Nla, true);
    let mut connector = ClientConnector::new(config, ([127, 0, 0, 1], 0).into());
    attach(&mut connector, Clipboard::rdp(true, true));
    crate::rdp::audio::attach(&mut connector, crate::desktop::audio::Playback::new());
    crate::rdp::drive::attach(&mut connector, Zeroizing::new(vec![0]), true);
    let declared = image::MESSAGE_LIMIT;
    let mut header = [5, 0, 1, 0, 0, 0, 0, 0];
    header[4..].copy_from_slice(&u32::try_from(declared - 8).unwrap().to_le_bytes());
    let big = fragment(declared, 1, &header);
    let outside = fragment(declared + 1, 1, &header);
    assert!(
        connector
            .static_channels
            .get_by_type_mut::<Rdpsnd>()
            .unwrap()
            .process(&big)
            .is_err()
    );
    assert!(
        connector
            .static_channels
            .get_by_type_mut::<Rdpdr>()
            .unwrap()
            .process(&big)
            .is_err()
    );
    let mut plain = ClientConnector::new(
        options::config(Size(800, 600), RdpSecurity::Nla, false),
        ([127, 0, 0, 1], 0).into(),
    );
    attach(&mut plain, Clipboard::new(false));
    assert!(
        plain
            .static_channels
            .get_by_type_mut::<CliprdrClient>()
            .unwrap()
            .process(&fragment(SVC_LIMIT + 1, 1, &header))
            .is_err()
    );
    let channel = connector
        .static_channels
        .get_by_type_mut::<image_channel::Channel>()
        .unwrap();
    let guard = channel
        .channel_processor_downcast_mut::<image_channel::Channel>()
        .unwrap();
    assert!(guard.inspect(&big).is_err()); // No open receipt.
    let (tx, _) = oneshot::channel();
    guard
        .client
        .downcast_backend_mut::<Backend>()
        .unwrap()
        .receiving = Some(ReceiptState::Active(tx));
    assert!(guard.inspect(&big).is_err()); // Text never gains the image limit.
    let (tx, rx) = oneshot::channel();
    guard
        .client
        .downcast_backend_mut::<Backend>()
        .unwrap()
        .receiving = Some(ReceiptState::Image(ImageReceipt {
        reply: tx,
        progress: None,
    }));
    let mut unrelated = header;
    unrelated[0] = 2;
    assert!(guard.inspect(&fragment(declared, 1, &unrelated)).is_err());
    assert!(guard.inspect(&fragment(declared, 1, &header[..4])).is_err());
    assert!(
        guard
            .inspect(&fragment(declared, 0x0020_0001, &header))
            .is_err()
    );
    assert!(guard.inspect(&outside).is_err());
    assert!(guard.inspect(&big).is_ok());
    drop(rx);
    assert!(
        guard
            .inspect(&fragment(declared, 2, &[0, 0, 0, 0]))
            .is_err()
    );
}

#[test]
fn changed_offer_and_abandoned_receipts_cannot_decode_previous_image() {
    let mut connector = ClientConnector::new(
        options::config(Size(800, 600), RdpSecurity::Nla, false),
        ([127, 0, 0, 1], 0).into(),
    );
    attach(&mut connector, Clipboard::rdp(false, true));
    let guard = connector
        .static_channels
        .get_by_type_mut::<image_channel::Channel>()
        .unwrap()
        .channel_processor_downcast_mut::<image_channel::Channel>()
        .unwrap();
    let response = FormatDataResponse::new_data(image::TOP_DOWN);
    guard
        .client
        .downcast_backend_mut::<Backend>()
        .unwrap()
        .on_format_data_response(response.clone());
    let (tx, mut rx) = oneshot::channel();
    let state = guard.client.downcast_backend_mut::<Backend>().unwrap();
    state.receiving = Some(ReceiptState::Image(ImageReceipt {
        reply: tx,
        progress: None,
    }));
    state.on_remote_copy(&[ClipboardFormat::new(DIB)]);
    assert!(state.has_remote_image && rx.try_recv().unwrap().is_none());
    assert!(matches!(state.receiving, Some(ReceiptState::Drain)));
    state.on_format_data_response(response.clone());
    assert!(state.receiving.is_none());
    let (tx, rx) = oneshot::channel();
    state.receiving = Some(ReceiptState::Image(ImageReceipt {
        reply: tx,
        progress: None,
    }));
    drop(rx);
    state.on_format_data_response(response);
    assert!(state.receiving.is_none());
}
