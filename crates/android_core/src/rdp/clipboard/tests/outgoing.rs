use super::*;
use ironrdp::pdu::rdp::{
    client_info::CompressionType,
    headers::{
        CompressionFlags, ShareControlHeader, ShareControlPdu, ShareDataHeader, ShareDataPdu,
        StreamPriority,
    },
    session_info::{
        InfoData, InfoType, LogonInfo, LogonInfoVersion1, LogonInfoVersion2, SaveSessionInfoPdu,
    },
};
use std::sync::atomic::{AtomicBool, Ordering};

const ACCOUNT: &str = "LAB\\Fixture";
const PIXEL: [u8; 4] = [21, 43, 87, 255];

async fn negotiated(account: Option<&str>) -> (Arc<DesktopViewer>, DuplexStream) {
    let (viewer, mut peer) = fixture_owner(
        Clipboard::rdp_image_offer(),
        Controls::ViewOnly,
        account.map(|name| (name.to_owned(), 1)),
    );
    assert!(!viewer.image_offer_available());
    send(&mut peer, Pdu::MonitorReady).await;
    send(&mut peer, Pdu::FormatListResponse(FormatListResponse::Ok)).await;
    viewer.clone().next_frame().await.unwrap();
    assert!(
        matches!(parse::<Pdu>(&receive(&mut peer).await).unwrap(), Pdu::Capabilities(cap) if !cap.flags().contains(Flags::STREAM_FILECLIP_ENABLED))
    );
    assert!(matches!(
        parse::<Pdu>(&receive(&mut peer).await).unwrap(),
        Pdu::TemporaryDirectory(_)
    ));
    assert!(
        matches!(parse::<Pdu>(&receive(&mut peer).await).unwrap(), Pdu::FormatList(f) if f.get_formats(true).unwrap().is_empty())
    );
    assert!(!viewer.image_offer_available());
    assert!(!viewer.clipboard_available() && !viewer.image_preview_available());
    (viewer, peer)
}

fn named(user: &str, domain: &str, id: u32, long: bool) -> (InfoType, InfoData) {
    let logon_info = LogonInfo {
        user_name: user.into(),
        domain_name: domain.into(),
        session_id: id,
    };
    if long {
        (
            InfoType::LogonLong,
            InfoData::LogonInfoV2(LogonInfoVersion2 { logon_info }),
        )
    } else {
        (
            InfoType::Logon,
            InfoData::LogonInfoV1(LogonInfoVersion1 { logon_info }),
        )
    }
}

async fn logon(viewer: &Arc<DesktopViewer>, peer: &mut DuplexStream, report: (InfoType, InfoData)) {
    let (info_type, info_data) = report;
    let data = encode_vec(&ShareControlHeader {
        share_control_pdu: ShareControlPdu::Data(ShareDataHeader {
            share_data_pdu: ShareDataPdu::SaveSessionInfo(SaveSessionInfoPdu {
                info_type,
                info_data,
            }),
            stream_priority: StreamPriority::Medium,
            compression_flags: CompressionFlags::empty(),
            compression_type: CompressionType::K8,
        }),
        pdu_source: 1001,
        share_id: 1,
    })
    .unwrap();
    let packet = encode_vec(&X224(SendDataIndication {
        initiator_id: 1001,
        channel_id: 1003,
        user_data: data.into(),
    }))
    .unwrap();
    peer.write_all(&packet).await.unwrap();
    viewer.clone().next_frame().await.unwrap();
}

async fn request(peer: &mut DuplexStream, format: ClipboardFormatId) {
    send(peer, Pdu::FormatDataRequest(FormatDataRequest { format })).await;
}

async fn unsupported(peer: &mut DuplexStream) {
    assert!(matches!(parse::<Pdu>(&receive(peer).await).unwrap(),
        Pdu::FormatDataResponse(pdu) if pdu.is_error()));
}

async fn received_image(viewer: &DesktopViewer, peer: &mut DuplexStream, expected: &[u8]) {
    let mut payload = Vec::new();
    loop {
        let chunk = receive_chunk(peer).await;
        if payload.is_empty() {
            // The remaining DIB alone cannot fit in the fixture's 8 KiB pipe.
            assert!(expected.len() - chunk.len() > 8192);
            assert_eq!(viewer.clipboard_image_response_written_bytes(), None);
        }
        assert_eq!(
            usize::try_from(u32::from_le_bytes(chunk[..4].try_into().unwrap())).unwrap(),
            expected.len() + 8
        );
        let flags = u32::from_le_bytes(chunk[4..8].try_into().unwrap());
        assert_eq!(flags & 1 != 0, payload.is_empty());
        payload.extend_from_slice(&chunk[8..]);
        assert!(payload.len() <= expected.len() + 8);
        if flags & 2 != 0 {
            break;
        }
    }
    assert_eq!(payload.len(), expected.len() + 8);
    assert!(matches!(parse::<Pdu>(&payload).unwrap(),
        Pdu::FormatDataResponse(pdu) if !pdu.is_error() && pdu.data() == expected));
}

#[tokio::test]
async fn authenticated_view_only_offers_one_exact_dib_after_its_own_ack() {
    tokio::time::timeout(Duration::from_secs(20), async {
        let (viewer, mut peer) = negotiated(Some(ACCOUNT)).await;
        assert!(matches!(
            viewer.clone().click(0, 0, 1).await,
            Err(crate::rdp::Permission)
        ));
        assert!(
            !viewer
                .clone()
                .offer_clipboard_image(1, 1, PIXEL.to_vec())
                .await
                .unwrap()
        );
        logon(
            &viewer,
            &mut peer,
            (InfoType::PlainNotify, InfoData::PlainNotify),
        )
        .await;
        assert!(!viewer.image_offer_available());
        logon(&viewer, &mut peer, named("fixture", "LAB", 77, true)).await;
        assert!(viewer.image_offer_available());

        let (w, h) = (128, 128);
        let bgra = PIXEL.repeat(usize::from(w) * usize::from(h));
        let dib = encode_clipboard_dib(w, h, &bgra).unwrap();
        assert!(dib.len() > crate::rdp::SVC_LIMIT);
        let completed = AtomicBool::new(false);
        let caller = async {
            assert!(
                viewer
                    .clone()
                    .offer_clipboard_image(w, h, bgra)
                    .await
                    .unwrap()
            );
            assert!(!viewer.image_offer_available());
        };
        let pump = async {
            while !completed.load(Ordering::Acquire) {
                viewer.clone().next_frame().await.unwrap();
            }
        };
        let wire = async {
            let announcement = receive(&mut peer).await;
            assert!(matches!(parse::<Pdu>(&announcement).unwrap(),
                Pdu::FormatList(f) if f.get_formats(true).unwrap() == [ClipboardFormat::new(DIB)]));

            assert_eq!(viewer.clipboard_image_response_written_bytes(), None);
            request(&mut peer, DIB).await; // Not the initialization ACK or the mere ad.
            unsupported(&mut peer).await;
            assert_eq!(viewer.clipboard_image_response_written_bytes(), None);
            send(&mut peer, Pdu::FormatListResponse(FormatListResponse::Ok)).await;
            request(&mut peer, TEXT).await;
            unsupported(&mut peer).await;
            assert_eq!(viewer.clipboard_image_response_written_bytes(), None);
            request(&mut peer, DIB).await;
            received_image(&viewer, &mut peer, &dib).await;
            request(&mut peer, DIB).await;
            unsupported(&mut peer).await;
            assert_eq!(
                viewer.clipboard_image_response_written_bytes(),
                Some(dib.len() as u32) // Excludes protocol headers and is not a paste receipt.
            );
            completed.store(true, Ordering::Release);
        };
        tokio::join!(biased; caller, pump, wire);
        assert!(
            !viewer
                .clone()
                .offer_clipboard_image(1, 1, PIXEL.to_vec())
                .await
                .unwrap()
        );
        viewer.disconnect();
        assert!(!viewer.image_offer_available());
        assert_eq!(viewer.clipboard_image_response_written_bytes(), None);
    })
    .await
    .unwrap();
}

#[tokio::test]
async fn wrong_account_or_changed_session_cannot_rearm_an_offer() {
    tokio::time::timeout(Duration::from_secs(20), async {
        // The same named PDU cannot enable a session without HYBRID_EX proof.
        let (viewer, mut peer) = negotiated(None).await;
        logon(&viewer, &mut peer, named("Fixture", "LAB", 11, false)).await;
        assert!(!viewer.image_offer_available());
        viewer.disconnect();

        for first_matches in [false, true] {
            let (viewer, mut peer) = negotiated(Some(ACCOUNT)).await;
            let principal = if first_matches { "Fixture" } else { "Other" };
            logon(&viewer, &mut peer, named(principal, "LAB", 11, false)).await;
            assert_eq!(viewer.image_offer_available(), first_matches);
            logon(&viewer, &mut peer, named("Fixture", "LAB", 12, true)).await;
            assert!(!viewer.image_offer_available());
            logon(&viewer, &mut peer, named("Fixture", "LAB", 11, false)).await;
            assert!(!viewer.image_offer_available());
            assert!(
                !viewer
                    .clone()
                    .offer_clipboard_image(1, 1, PIXEL.to_vec())
                    .await
                    .unwrap()
            );
            request(&mut peer, DIB).await;
            viewer.clone().next_frame().await.unwrap();
            unsupported(&mut peer).await;
            viewer.disconnect();
        }
    })
    .await
    .unwrap();
}

#[test]
fn opaque_dib_is_bounded_bottom_up_and_has_no_hidden_transparent_pixels() {
    let pixels = [
        0, 0, 255, 255, 0, 255, 0, 255, 255, 0, 0, 255, 255, 255, 255, 255,
    ];
    let dib = encode_clipboard_dib(2, 2, &pixels).unwrap();
    assert_eq!(&dib[..40], &image::BOTTOM_UP[..40]);
    assert_eq!(&dib[40..], &image::BOTTOM_UP[40..]);
    assert!(encode_clipboard_dib(1, 1, &[1, 2, 3, 0]).is_none());
    assert!(encode_clipboard_dib(1, 1, &[1, 2, 3]).is_none());
    assert!(encode_clipboard_dib(1025, 1, &[]).is_none());
    assert!(encode_clipboard_dib(1024, 1024, &[]).is_none());
    let border = PIXEL.repeat(320_000);
    assert!(encode_clipboard_dib(1000, 320, &border).is_some());
    assert!(encode_clipboard_dib(1000, 321, &border).is_none());
}

#[test]
fn premature_duplicate_or_malformed_offer_control_cannot_admit_a_payload() {
    for pdu in [
        &[3, 0, 1, 0, 4, 0, 0, 0][..],
        &[3, 0, 3, 0, 0, 0, 0, 0][..],
        &[4, 0, 0, 0, 4, 0, 0, 0, 8, 0, 0, 0, 0][..],
        &[4, 0, 1, 0, 4, 0, 0, 0, 8, 0, 0, 0][..],
    ] {
        assert!(offer::validate_control(pdu).is_err());
    }
    let mut connector = ClientConnector::new(
        options::config(Size(8, 8), RdpSecurity::Nla, false),
        ([127, 0, 0, 1], 0).into(),
    );
    let box_ = Clipboard::rdp_image_offer();
    attach(&mut connector, box_.clone());
    let channel = connector
        .static_channels
        .get_by_type_mut::<image_channel::Channel>()
        .unwrap();
    // Outbound-only never inherits inbound-preview's larger cap.
    let big = [0x01, 0x80, 0, 0, 1, 0, 0, 0, 5, 0, 1, 0];
    assert!(channel.process(&big).is_err());
    let state = channel
        .channel_processor_downcast_mut::<image_channel::Channel>()
        .unwrap()
        .client
        .downcast_backend_mut::<Backend>()
        .unwrap();
    // Expiry and remote replacement drop a previously accepted stable offer.
    for replaced in [false, true] {
        box_.set_image_offer_verified(true);
        state.image_setup = Some(ImageSetup::Ready);
        state.offer = Some(Offer {
            payload: Payload::Image(encode_clipboard_dib(1, 1, &PIXEL).unwrap()),
            expires: if replaced {
                Instant::now() + OFFER_LIFETIME
            } else {
                Instant::now()
            },
        });
        if replaced {
            state.on_remote_copy(&[ClipboardFormat::new(DIB)]);
        }
        state.on_format_data_request(FormatDataRequest { format: DIB });
        assert!(matches!(state.reply.take(), Some(Reply::Pdu(pdu)) if pdu.is_error()));
        assert!(state.offer.is_none());
    }
}
