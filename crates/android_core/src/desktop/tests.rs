use super::*;
use std::sync::atomic::{AtomicBool, Ordering};
use tokio::io::{self, AsyncReadExt, AsyncWriteExt, DuplexStream};

fn welcome() -> Vec<u8> {
    let mut bytes = b"RFB 003.008\n\x02\x01\x02".to_vec();
    bytes.extend(0..16);
    bytes.extend([0; 4]); // Authenticated.
    bytes.extend([0, 16, 0, 8]);
    bytes.extend([0; 20]); // Ignored format, no desktop name.
    bytes
}

fn password() -> Zeroizing<Vec<u8>> {
    Zeroizing::new(b"test".to_vec())
}

async fn fixture(interactive: bool) -> (Arc<DesktopViewer>, DuplexStream, oneshot::Sender<()>) {
    with_clipboard(interactive, false).await
}

async fn with_clipboard(
    interactive: bool,
    share: bool,
) -> (Arc<DesktopViewer>, DuplexStream, oneshot::Sender<()>) {
    let (stream, mut peer) = io::duplex(4096);
    peer.write_all(&welcome()).await.unwrap();
    let (retire, done) = oneshot::channel();
    let viewer = start(
        stream,
        password(),
        interactive,
        share,
        Arc::new(|| true),
        async move {
            let _ = done.await;
        },
    )
    .await
    .unwrap();
    let mut sent = [0; 58];
    peer.read_exact(&mut sent).await.unwrap();
    assert_eq!(&sent[..13], b"RFB 003.008\n\x02");
    // Independent fixture for "test" and challenge 00..0f.
    assert_eq!(
        &sent[13..29],
        &[
            81, 168, 159, 160, 1, 61, 114, 198, 85, 1, 149, 19, 175, 82, 194, 12
        ]
    );
    assert_eq!(sent[29], 1);
    assert_eq!(&sent[34..38], &[32, 24, 0, 1]);
    assert_eq!(&sent[50..], &[2, 0, 0, 1, 0, 0, 0, 0]);
    assert_eq!((viewer.width(), viewer.height()), (16, 8));
    (viewer, peer, retire)
}

#[test]
fn route_and_one_use_secret_constraints() {
    for port in [5900, 5999] {
        assert!(permitted(port, b"test"));
    }
    for port in [0, 22, 3389, 5899, 6000, 65535] {
        assert!(!permitted(port, b"test"));
    }
    for bad in [&b""[..], b"a\0b", b"\xff", b"123456789"] {
        assert!(!permitted(5901, bad));
    }
}

#[tokio::test]
async fn no_anonymous_fallback_or_retries() {
    let mut bad = welcome();
    bad[34] = 1;
    for (transcript, expected) in [
        (b"RFB 003.007\n".to_vec(), 0),
        (b"RFB 003.008\n\x01\x01".to_vec(), 12),
        (bad, 29),
    ] {
        let (mut stream, mut peer) = io::duplex(128);
        peer.write_all(&transcript).await.unwrap();
        peer.shutdown().await.unwrap();
        let result = protocol::handshake(&mut stream, password()).await;
        assert!(matches!(
            (expected, result),
            (0, Err(Failed)) | (12, Err(Trust)) | (29, Err(Permission))
        ));
        drop(stream);
        let mut reply = Vec::new();
        peer.read_to_end(&mut reply).await.unwrap();
        assert_eq!(reply.len(), expected);
    }
}

#[tokio::test]
async fn server_bounds_reject_invalid_sizes_and_long_names() {
    for (offset, bad) in [
        (35, [0, 0, 0, 1]),
        (35, [0xff, 0xff, 0, 1]),
        (35, [8, 0, 8, 0]),
        (55, [0, 0, 16, 1]),
    ] {
        let mut packet = welcome();
        packet[offset..offset + 4].copy_from_slice(&bad);
        let (mut stream, mut peer) = io::duplex(128);
        peer.write_all(&packet).await.unwrap();
        peer.shutdown().await.unwrap();
        assert!(matches!(
            protocol::handshake(&mut stream, password()).await,
            Err(Failed)
        ));
    }
}

const FRAME: &[u8] = &[
    0, 0, 0, 1, 0, 1, 0, 2, 0, 2, 0, 1, 0, 0, 0, 0, 1, 2, 3, 0, 4, 5, 6, 1,
];

#[tokio::test]
async fn still_frame_wait_does_not_block_paired_deliberate_input() {
    let (viewer, mut peer, _retire) = fixture(true).await;
    let poll = tokio::spawn(viewer.clone().next_frame());
    let mut request = [0; 10];
    peer.read_exact(&mut request).await.unwrap();
    assert_eq!(request, [3, 0, 0, 0, 0, 0, 0, 16, 0, 8]);
    assert!(viewer.clone().click(16, 0, 1).await.is_err());
    assert!(viewer.clone().click(1, 7, 8).await.is_err());
    assert!(viewer.clone().press(0xffe3).await.is_err()); // No held Ctrl.
    viewer.clone().click(15, 7, 3).await.unwrap();
    viewer.clone().press(0xff0d).await.unwrap();
    viewer.clone().switch_windows().await.unwrap();
    viewer.clone().send_terminal_shortcut().await.unwrap();
    assert!(viewer.clone().move_pointer(16, 7).await.is_err());
    viewer.clone().move_pointer(14, 6).await.unwrap();
    let mut actions = [0; 114];
    peer.read_exact(&mut actions).await.unwrap();
    assert_eq!(&actions[..12], &[5, 4, 0, 15, 0, 7, 5, 0, 0, 15, 0, 7]);
    assert_eq!(
        &actions[12..28],
        &[4, 1, 0, 0, 0, 0, 255, 13, 4, 0, 0, 0, 0, 0, 255, 13]
    );
    assert_eq!(
        &actions[28..60],
        &[
            4, 1, 0, 0, 0, 0, 255, 233, 4, 1, 0, 0, 0, 0, 255, 9, 4, 0, 0, 0, 0, 0, 255, 9, 4, 0,
            0, 0, 0, 0, 255, 233,
        ]
    );
    assert_eq!(
        &actions[60..108],
        &[
            4, 1, 0, 0, 0, 0, 255, 227, 4, 1, 0, 0, 0, 0, 255, 233, 4, 1, 0, 0, 0, 0, 0, b't', 4,
            0, 0, 0, 0, 0, 0, b't', 4, 0, 0, 0, 0, 0, 255, 233, 4, 0, 0, 0, 0, 0, 255, 227,
        ]
    );
    assert_eq!(&actions[108..], &[5, 0, 0, 14, 0, 6]);
    peer.write_all(FRAME).await.unwrap();
    let rects = poll.await.unwrap().unwrap();
    let r = &rects[0];
    assert_eq!((r.x, r.y, r.width, r.height), (1, 2, 2, 1));
    assert_eq!(r.bgra, [1, 2, 3, 255, 4, 5, 6, 255]);
    peer.write_all(&[0, 0, 0, 0]).await.unwrap();
    assert!(viewer.clone().next_frame().await.unwrap().is_empty());
    peer.read_exact(&mut request).await.unwrap();
    assert_eq!(request, [3, 1, 0, 0, 0, 0, 0, 16, 0, 8]);
    viewer.disconnect();
    assert!(!viewer.connected());
}

#[tokio::test]
async fn idle_bell_and_cut_text_do_not_resend_or_enable_input() {
    let (viewer, mut peer, _retire) = fixture(false).await;
    assert!(matches!(
        viewer.clone().click(0, 0, 1).await,
        Err(Permission)
    ));
    assert!(matches!(
        viewer.clone().move_pointer(0, 0).await,
        Err(Permission)
    ));
    assert!(matches!(viewer.clone().press(65).await, Err(Permission)));
    assert!(matches!(
        viewer.clone().switch_windows().await,
        Err(Permission)
    ));
    assert!(matches!(
        viewer.clone().send_terminal_shortcut().await,
        Err(Permission)
    ));
    assert!(matches!(
        viewer.clone().type_text(b"a".to_vec()).await,
        Err(Permission)
    ));
    assert!(viewer.clone().next_frame().await.unwrap().is_empty()); // Idle before the message.
    peer.write_all(&[2, 3, 0, 0, 0, 0, 0, 0, 2, 65, 66])
        .await
        .unwrap();
    peer.write_all(FRAME).await.unwrap();
    for _ in 0..2 {
        assert!(viewer.clone().next_frame().await.unwrap().is_empty());
    }
    assert_eq!(viewer.clone().next_frame().await.unwrap().len(), 1);
    viewer.disconnect();
    let mut sent = Vec::new();
    peer.read_to_end(&mut sent).await.unwrap();
    assert_eq!(sent, [3, 0, 0, 0, 0, 0, 0, 16, 0, 8]);
}

#[tokio::test]
async fn bad_encodings_bounds_and_oversized_cumulative_updates_fail_closed() {
    for (i, val) in [(0, 9), (2, 8), (4, 255), (7, 8), (9, 0), (15, 1)] {
        let mut raw = FRAME.to_vec();
        raw[i] = val;
        assert!(matches!(
            protocol::update(&mut &raw[..], Size(16, 8), false, None).await,
            Err(Failed)
        ));
    }
    let mut huge = vec![0, 0, 0, 2, 0, 0, 0, 0, 8, 0, 4, 128, 0, 0, 0, 0];
    huge.resize(16 + 2048 * 1152 * 4, 0);
    huge.extend_from_slice(&FRAME[4..]);
    assert!(matches!(
        protocol::update(&mut &huge[..], Size(2048, 1152), false, None).await,
        Err(Failed)
    ));
    let mut cut = &[3, 0, 0, 0, 0, 1, 0, 1][..];
    assert!(matches!(
        protocol::update(&mut cut, Size(16, 8), false, None).await,
        Err(Failed)
    ));
}

#[tokio::test]
async fn disconnect_retirement_or_caller_cancellation_closes_partial_frames() {
    for mode in 0..3 {
        let (viewer, mut peer, retire) = fixture(true).await;
        let poll = tokio::spawn(viewer.clone().next_frame());
        let mut request = [0; 10];
        peer.read_exact(&mut request).await.unwrap();
        peer.write_all(&FRAME[..6]).await.unwrap();
        match mode {
            0 => viewer.disconnect(),
            1 => retire.send(()).unwrap(),
            _ => poll.abort(),
        }
        let result = timeout(Duration::from_secs(2), poll).await.unwrap();
        assert!(!matches!(result, Ok(Ok(_))));
        assert!(
            timeout(Duration::from_secs(2), peer.read_u8())
                .await
                .unwrap()
                .is_err()
        );
        assert!(!viewer.connected());
        assert!(viewer.clone().press(65).await.is_err());
    }
}

#[tokio::test]
async fn retired_before_handshake_never_writes() {
    let (stream, mut peer) = io::duplex(128);
    let active = AtomicBool::new(false);
    peer.write_all(&welcome()).await.unwrap();
    let result = start(
        stream,
        password(),
        false,
        false,
        Arc::new(move || active.load(Ordering::Acquire)),
        std::future::pending(),
    )
    .await;
    assert!(matches!(result, Err(Offline)));
    assert!(peer.read_u8().await.is_err());
}

#[tokio::test]
async fn truncated_rectangle_is_terminal_not_an_idle_tick() {
    let (viewer, mut peer, _retire) = fixture(false).await;
    peer.write_all(&FRAME[..18]).await.unwrap();
    peer.shutdown().await.unwrap();
    assert!(matches!(viewer.clone().next_frame().await, Err(Offline)));
    assert!(!viewer.connected());
}

#[tokio::test]
async fn partial_message_times_out_and_prevents_any_further_requests() {
    let (viewer, mut peer, _retire) = fixture(true).await;
    peer.write_all(&FRAME[..6]).await.unwrap();
    let result = timeout(Duration::from_secs(20), viewer.clone().next_frame())
        .await
        .unwrap();
    assert!(matches!(result, Err(Offline)));
    assert!(!viewer.connected());
    assert!(viewer.clone().click(1, 1, 1).await.is_err());
}

#[tokio::test]
async fn text_is_one_explicit_write_of_paired_keysyms_or_nothing() {
    let (viewer, mut peer, _retire) = fixture(true).await;
    for invalid in [
        vec![],
        vec![0xff],
        vec![b'a'; 129],
        "é".repeat(257).into_bytes(),
        b"a\n".to_vec(),
        b"b\r".to_vec(),
        b"c\t".to_vec(),
        "d\u{202e}".as_bytes().to_vec(),
        "e\u{2028}".as_bytes().to_vec(),
    ] {
        assert!(viewer.clone().type_text(invalid).await.is_err());
    }
    {
        let _pending = viewer.events.try_lock().unwrap();
        assert!(viewer.clone().type_text(b"a".to_vec()).await.is_err());
    }
    viewer
        .clone()
        .type_text(" é界😀".as_bytes().to_vec())
        .await
        .unwrap();
    viewer.disconnect();
    assert!(viewer.clone().type_text(b"x".to_vec()).await.is_err());
    let mut sent = Vec::new();
    peer.read_to_end(&mut sent).await.unwrap();
    assert_eq!(sent.len(), 4 * 16);
    for (pair, key) in sent
        .as_chunks::<16>()
        .0
        .iter()
        .zip([32_u32, 0xe9, 0x0100_754c, 0x0101_f600])
    {
        let [a, b, c, d] = key.to_be_bytes();
        assert_eq!(pair, &[4, 1, 0, 0, a, b, c, d, 4, 0, 0, 0, a, b, c, d]);
    }
}

mod copy_rect;
mod sharing;

#[tokio::test]
async fn transport_probe_stops_before_selecting_security_or_sending_login() {
    for (offer, supported) in [
        (b"\x02\x01\x02".as_slice(), true),
        (b"\x01\x01".as_slice(), false),
    ] {
        let (mut probe, mut peer) = io::duplex(128);
        peer.write_all(b"RFB 003.008\n").await.unwrap();
        peer.write_all(offer).await.unwrap();
        assert_eq!(protocol::verify_offer(&mut probe).await.is_ok(), supported);
        drop(probe);
        let mut observed = Vec::new();
        peer.read_to_end(&mut observed).await.unwrap();
        assert_eq!(observed, b"RFB 003.008\n");
    }
}

#[tokio::test]
async fn vnc_login_check_sends_the_challenge_response_without_joining_a_desktop() {
    for accepted in [false, true] {
        let (mut probe, mut peer) = io::duplex(128);
        let client = async move {
            let outcome = protocol::verify_login(&mut probe, password()).await;
            drop(probe);
            outcome
        };
        let server = async move {
            peer.write_all(b"RFB 003.008\n\x02\x01\x02").await.unwrap();
            peer.write_all(&[0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15])
                .await
                .unwrap();
            let mut received = [0; 29];
            peer.read_exact(&mut received).await.unwrap();
            assert_eq!(&received[..13], b"RFB 003.008\n\x02");
            // Independent DES response for password "test" and challenge 00..0f.
            assert_eq!(
                &received[13..],
                &[
                    81, 168, 159, 160, 1, 61, 114, 198, 85, 1, 149, 19, 175, 82, 194, 12
                ]
            );
            peer.write_u32(if accepted { 0 } else { 1 }).await.unwrap();
            let mut extra = [0];
            assert_eq!(
                peer.read(&mut extra).await.unwrap(),
                0,
                "password probe must close without sending ClientInit or framebuffer requests"
            );
        };
        let (outcome, ()) = timeout(Duration::from_secs(2), async {
            tokio::join!(client, server)
        })
        .await
        .expect("VNC login fixture did not finish");
        assert!(matches!(
            (accepted, outcome),
            (true, Ok(())) | (false, Err(Permission))
        ));
    }
}
