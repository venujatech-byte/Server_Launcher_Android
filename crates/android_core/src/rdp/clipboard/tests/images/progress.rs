use super::*;
use crate::desktop::clipboard::ClipboardImageProgress;
use tokio::sync::{mpsc, watch};

struct Notices(mpsc::Sender<(u32, u32)>);

impl ClipboardImageProgress for Notices {
    fn on_bytes(&self, received: u32, total: u32) {
        self.0.try_send((received, total)).unwrap();
    }
}

#[derive(Clone, Copy)]
enum End {
    Normal,
    InvalidDib,
    ChangedLength,
    RepeatedFirst,
    Eof,
    Closed,
    Canceled,
}

#[tokio::test]
async fn only_accepted_complete_body_bytes_advance_the_one_visible_request() {
    for end in [
        End::Normal,
        End::InvalidDib,
        End::ChangedLength,
        End::RepeatedFirst,
        End::Eof,
        End::Closed,
        End::Canceled,
    ] {
        tokio::time::timeout(Duration::from_secs(8), exchange(end))
            .await
            .unwrap();
    }
}

async fn exchange(end: End) {
    let (viewer, mut peer) = fixture_with(Clipboard::rdp(false, true));
    ready(&viewer, &mut peer).await;
    advertise(&viewer, &mut peer, &[ClipboardFormat::new(DIB)]).await;
    let (tx, mut notices) = mpsc::channel(4);
    let (cancel, canceled) = oneshot::channel();
    let done = AtomicBool::new(false);
    let image = async {
        let result = tokio::select! {
            biased;
            result = viewer.clone().receive_clipboard_image(Some(Box::new(Notices(tx)))) => Some(result),
            _ = canceled => None,
        };
        done.store(true, Ordering::Release);
        if matches!(end, End::Canceled) {
            assert!(result.is_none());
            return;
        }
        let result = result.unwrap();
        match end {
            End::Normal => {
                let image = result.unwrap().unwrap();
                assert_eq!((image.width, image.height), (256, 128));
            }
            End::InvalidDib => assert!(result.unwrap().is_none()),
            _ => assert!(matches!(result, Err(crate::ssh::RemoteError::Offline))),
        }
    };
    let frames = async {
        while !done.load(Ordering::Acquire) {
            if viewer.clone().next_frame().await.is_err() {
                break;
            }
        }
    };
    let remote = async {
        assert!(matches!(parse::<Pdu>(&receive(&mut peer).await).unwrap(),
            Pdu::FormatDataRequest(req) if req.format == DIB));
        let mut dib = swatch(256, 128);
        if matches!(end, End::InvalidDib) {
            dib[4..8].copy_from_slice(&2049_u32.to_le_bytes());
        }
        let packet =
            encode_vec(&Pdu::FormatDataResponse(FormatDataResponse::new_data(&dib))).unwrap();
        assert_eq!(packet.len(), 131_120);
        assert!(notices.try_recv().is_err()); // Not even the total is known yet.
        send_part(&mut peer, packet.len(), 0x11, &packet[..CHUNK]).await;
        assert_eq!(notices.recv().await, Some((1592, 131_112)));
        match end {
            End::ChangedLength => {
                send_part(&mut peer, packet.len() + 1, 0x10, &packet[CHUNK..2 * CHUNK]).await;
            }
            End::RepeatedFirst => {
                // This would offer another apparent first count, but the
                // pinned assembler rejects it before publication.
                send_part(&mut peer, packet.len(), 0x11, &packet[..CHUNK]).await;
            }
            End::Eof => {
                // No terminal MCS packet follows the first accepted one.
                peer.shutdown().await.unwrap();
            }
            End::Closed => viewer.disconnect(),
            End::Canceled => cancel.send(()).unwrap(),
            End::Normal | End::InvalidDib => {
                let all = packet.chunks(CHUNK);
                let length = all.len();
                // First progress, then >=64 KiB newly accepted without polling.
                for (i, part) in all.enumerate().skip(1) {
                    let last = i + 1 == length;
                    send_part(
                        &mut peer,
                        packet.len(),
                        0x10 | if last { 2 } else { 0 },
                        part,
                    )
                    .await;
                    if i == 41 {
                        assert_eq!(notices.recv().await, Some((67_192, 131_112)));
                    }
                }
            }
        }
        // The terminal result (even unsupported DIB) is not another byte event.
        assert_eq!(notices.recv().await, None);
        if matches!(end, End::Canceled) {
            assert!(!viewer.connected());
        }
    };
    tokio::join!(biased; image, frames, remote);
}

#[test]
fn retiring_the_original_image_receipt_revokes_tentative_progress() {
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
    let (tx, mut old) = oneshot::channel();
    let (counts, progress) = watch::channel((0, 0));
    guard
        .client
        .downcast_backend_mut::<Backend>()
        .unwrap()
        .receiving = Some(ReceiptState::Image(ImageReceipt {
        reply: tx,
        progress: Some(Arc::new(counts)),
    }));
    let total = 128;
    let mut head = [0; 10];
    head[..8].copy_from_slice(&[5, 0, 1, 0, 120, 0, 0, 0]);
    let candidate = guard.inspect(&fragment(total, 1, &head)).unwrap().unwrap();
    assert_eq!(*progress.borrow(), (0, 0)); // Preflight never emits by itself.
    let state = guard.client.downcast_backend_mut::<Backend>().unwrap();
    state.on_remote_copy(&[ClipboardFormat::new(DIB)]);
    assert!(old.try_recv().unwrap().is_none());
    candidate.publish();
    assert_eq!(*progress.borrow(), (0, 0));
    assert!(progress.has_changed().is_err());

    // Artificially replace the waiter. Even an accepted-looking continuation
    // from the previous first fragment cannot advance its different sender.
    let (tx, _new) = oneshot::channel();
    let (counts, progress) = watch::channel((0, 0));
    guard
        .client
        .downcast_backend_mut::<Backend>()
        .unwrap()
        .receiving = Some(ReceiptState::Image(ImageReceipt {
        reply: tx,
        progress: Some(Arc::new(counts)),
    }));
    assert!(
        guard
            .inspect(&fragment(total, 0, &[0; 10]))
            .unwrap()
            .is_none()
    );
    assert_eq!(*progress.borrow(), (0, 0));

    // The same recognized channel can handle compatible short inputs with no
    // observable counters. This must not tighten the pre-existing parser.
    assert!(
        guard
            .inspect(&fragment(48, 1, &head[..4]))
            .unwrap()
            .is_none()
    );
    assert!(guard.inspect(&fragment(48, 2, &[0; 44])).unwrap().is_none());
    assert!(
        guard
            .inspect(&fragment(8, 3, &[5, 0, 2, 0, 0, 0, 0, 0]))
            .unwrap()
            .is_none()
    );
    assert_eq!(*progress.borrow(), (0, 0));
}
