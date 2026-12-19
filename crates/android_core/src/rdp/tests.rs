use super::{RdpSecurity::*, *};
use crate::desktop::Input;
use ironrdp::{
    core::{decode, encode_vec},
    pdu::{
        input::{
            fast_path::{FastPathInput, FastPathInputEvent as Event, KeyboardFlags as Key},
            mouse::PointerFlags as Mouse,
        },
        nego::{
            ConnectionConfirm, ConnectionRequest, FailureCode, ResponseFlags,
            SecurityProtocol as Protocol,
        },
        x224::X224,
    },
    session::ActiveStageBuilder,
};
use ironrdp_tokio::TokioFramed;
use tokio::{
    io::{self, AsyncReadExt, AsyncWriteExt, DuplexStream},
    sync::oneshot,
};

fn login(security: RdpSecurity) -> Login {
    Login::new(
        vec![1; 32],
        "LAB\\Example User".into(),
        b"unused".to_vec(),
        1024,
        768,
        security,
        None,
    )
    .unwrap()
}

#[test]
fn image_offer_transport_requires_explicit_early_authorization_and_an_assigned_channel() {
    for protocol in [
        Protocol::SSL,
        Protocol::HYBRID,
        Protocol::HYBRID | Protocol::HYBRID_EX,
    ] {
        assert!(!offer_transport(protocol, Some(1004)));
    }
    assert!(!offer_transport(Protocol::HYBRID_EX, None));
    assert!(!offer_transport(Protocol::HYBRID_EX, Some(0)));
    assert!(offer_transport(Protocol::HYBRID_EX, Some(1004)));
}

#[test]
fn rejects_ambiguous_or_unbounded_forms_before_ssh() {
    for good in [
        "owner",
        "LAB\\Some User",
        "alice.smith@group.example",
        "local_account-1",
    ] {
        assert!(options::valid_user(good));
    }
    for bad in [
        "",
        " leading",
        "trailing ",
        "x\\u@d",
        "a@@d",
        "@d",
        "x@-domain",
        "x\\",
        "x\\u\\z",
        "x\nuser",
        "alice:pw",
    ] {
        assert!(!options::valid_user(bad));
    }
    assert!(!options::valid_user(&"a".repeat(129)));
    for (pin, password, width, height) in [
        (vec![1; 31], vec![1], 640, 480),
        (vec![0; 32], vec![1], 640, 480),
        (vec![1; 32], vec![], 640, 480),
        (vec![1; 32], vec![0], 640, 480),
        (vec![1; 32], vec![255], 640, 480),
        (vec![1; 32], vec![65; 513], 640, 480),
        (vec![1; 32], vec![1], 641, 480),
        (vec![1; 32], vec![1], 1920, 1201),
    ] {
        assert!(Login::new(pin, "owner".into(), password, width, height, XrdpTls, None).is_err());
    }
}

#[test]
fn file_snapshot_is_opt_in_and_bounded_before_ssh() {
    for (length, valid) in [(0, false), (1, true), (1_048_576, true), (1_048_577, false)] {
        let login = Login::new(
            vec![1; 32],
            "owner".into(),
            b"unused".to_vec(),
            800,
            600,
            Nla,
            Some(vec![0; length]),
        );
        assert_eq!(login.is_ok(), valid);
    }
    assert!(login(XrdpTls).shared_file.is_none());
}

#[tokio::test]
async fn matching_protocol_requires_tls_and_other_choices_emit_nothing_after_x224() {
    let confirm = |protocol, trailing| {
        let mut reply = encode_vec(&X224(ConnectionConfirm::Response {
            flags: ResponseFlags::empty(),
            protocol,
        }))
        .unwrap();
        if trailing {
            reply.push(0);
        }
        reply
    };
    let refuse = |code| encode_vec(&X224(ConnectionConfirm::Failure { code })).unwrap();
    let malformed = || vec![3, 0, 0, 7, 2, 0, 0]; // Invalid X.224 TPDU type.
    for (mode, reply, should_start_tls) in [
        (Nla, confirm(Protocol::HYBRID, false), true),
        (Nla, confirm(Protocol::HYBRID_EX, false), true),
        (Nla, confirm(Protocol::SSL, false), false),
        (Nla, confirm(Protocol::HYBRID | Protocol::SSL, false), false),
        (Nla, confirm(Protocol::HYBRID, true), false),
        (Nla, confirm(Protocol::empty(), false), false),
        (Nla, refuse(FailureCode::SSL_REQUIRED_BY_SERVER), false),
        (Nla, Vec::new(), false),
        (Nla, malformed(), false),
        (XrdpTls, confirm(Protocol::SSL, false), true),
        (XrdpTls, confirm(Protocol::SSL, true), false),
        (XrdpTls, confirm(Protocol::HYBRID, false), false),
        (XrdpTls, confirm(Protocol::empty(), false), false),
        (
            XrdpTls,
            refuse(FailureCode::HYBRID_REQUIRED_BY_SERVER),
            false,
        ),
        (XrdpTls, Vec::new(), false),
        (XrdpTls, malformed(), false),
    ] {
        let (client, mut server) = io::duplex(16384);
        let peer = async {
            let mut request = [0; 19];
            server.read_exact(&mut request).await.unwrap();
            let request = decode::<X224<ConnectionRequest>>(&request).unwrap().0;
            assert!(request.nego_data.is_none());
            assert_eq!(
                request.protocol,
                match mode {
                    Nla => Protocol::HYBRID | Protocol::HYBRID_EX,
                    XrdpTls => Protocol::SSL,
                }
            );
            server.write_all(&reply).await.unwrap();
            server.shutdown().await.unwrap();
            let mut after = Vec::new();
            server.read_to_end(&mut after).await.unwrap();
            if should_start_tls {
                assert!(after.starts_with(&[22, 3])); // TLS handshake, never an RDP login
            } else {
                assert!(after.is_empty());
            }
            assert!(!after.windows(7).any(|w| w == b"Example"));
            assert!(!after.windows(6).any(|w| w == b"unused"));
            assert!(!after.windows(20).any(|w| w == b"fixture-only-payload"));
        };
        let mut request = login(mode);
        request.shared_file = Some(Zeroizing::new(b"fixture-only-payload".to_vec()));
        let (outcome, ()) = tokio::join!(handshake::connect(client, request), peer);
        if should_start_tls {
            assert!(matches!(outcome, Err(Trust)));
        } else {
            assert!(matches!(outcome, Err(RemoteError::RdpNegotiation)));
        }
    }
}

#[test]
fn input_uses_one_paired_message_and_rejects_unknown_keys() {
    let events = |input| decode::<FastPathInput>(&input::encode(input).unwrap()).unwrap();
    let key = events(Input::Press(0xff51));
    assert_eq!(
        key.input_events(),
        &[
            Event::KeyboardEvent(Key::EXTENDED, 0x4b),
            Event::KeyboardEvent(Key::EXTENDED | Key::RELEASE, 0x4b),
        ]
    );
    assert_eq!(
        events(Input::Press(65)).input_events(),
        &[
            Event::UnicodeKeyboardEvent(Key::empty(), 65),
            Event::UnicodeKeyboardEvent(Key::RELEASE, 65),
        ]
    );
    assert!(input::encode(Input::Press(0xffe1)).is_err());
    assert_eq!(
        events(Input::SwitchWindows).input_events(),
        &[
            Event::KeyboardEvent(Key::empty(), 0x38),
            Event::KeyboardEvent(Key::empty(), 0x0f),
            Event::KeyboardEvent(Key::RELEASE, 0x0f),
            Event::KeyboardEvent(Key::RELEASE, 0x38),
        ]
    );
    assert_eq!(
        events(Input::PasteClipboard).input_events(),
        &[
            Event::KeyboardEvent(Key::empty(), 0x1d),
            Event::KeyboardEvent(Key::empty(), 0x2f),
            Event::KeyboardEvent(Key::RELEASE, 0x2f),
            Event::KeyboardEvent(Key::RELEASE, 0x1d),
        ]
    );
    assert_eq!(
        events(Input::TerminalShortcut).input_events(),
        &[
            Event::KeyboardEvent(Key::empty(), 0x1d),
            Event::KeyboardEvent(Key::empty(), 0x38),
            Event::KeyboardEvent(Key::empty(), 0x14),
            Event::KeyboardEvent(Key::RELEASE, 0x14),
            Event::KeyboardEvent(Key::RELEASE, 0x38),
            Event::KeyboardEvent(Key::RELEASE, 0x1d),
        ]
    );
    assert!(
        matches!(events(Input::MovePointer { x: 7, y: 2 }).input_events(), [Event::MouseEvent(m)]
        if m.flags == Mouse::MOVE && m.x_position == 7 && m.y_position == 2 && m.number_of_wheel_rotation_units == 0)
    );
    let mouse = |button| events(Input::Click { x: 7, y: 2, button });
    assert!(
        matches!(mouse(3).input_events(), [Event::MouseEvent(m), Event::MouseEvent(d), Event::MouseEvent(u)]
        if m.flags == Mouse::MOVE && d.flags == Mouse::RIGHT_BUTTON | Mouse::DOWN
        && u.flags == Mouse::RIGHT_BUTTON && u.x_position == 7 && u.y_position == 2)
    );
    assert!(
        matches!(mouse(5).input_events(), [_, Event::MouseEvent(w)] if w.number_of_wheel_rotation_units == -120)
    );
}

fn viewer(interactive: bool) -> (Arc<DesktopViewer>, DuplexStream, oneshot::Sender<()>) {
    let (stream, peer) = io::duplex(8192);
    let (retire, done) = oneshot::channel();
    let route = Route::new(Arc::new(|| true));
    let framed = TokioFramed::new(route.guard(stream));
    let stage = ActiveStageBuilder {
        static_channels: Default::default(),
        user_channel_id: 1001,
        io_channel_id: 1003,
        message_channel_id: None,
        share_id: 1,
        compression_type: None,
        enable_server_pointer: false,
        pointer_software_rendering: false,
    }
    .build();
    let size = Size::checked(8, 8).unwrap();
    let viewer = route
        .run(
            size,
            controls(InputFlags::all(), interactive).unwrap(),
            None,
            None,
            async move {
                let _ = done.await;
            },
            move |requests| screen::serve(framed, stage, size, 1003, None, None, requests),
        )
        .unwrap();
    (viewer, peer, retire)
}

// Fast-Path single uncompressed 2x2 TS_BITMAP_DATA. Source is bottom-up BGRX.
fn bitmap() -> Vec<u8> {
    bitmap_at(2, 1)
}

pub(super) fn bitmap_at(x: u16, y: u16) -> Vec<u8> {
    let mut bytes = vec![0, 43, 1, 38, 0];
    for n in [1, 1, x, y, x + 1, y + 1, 2, 2, 32, 0, 16] {
        bytes.extend(n.to_le_bytes());
    }
    bytes.extend([1, 2, 3, 0, 4, 5, 6, 0, 7, 8, 9, 0, 10, 11, 12, 0]);
    bytes
}

#[tokio::test]
async fn actual_bitmap_decode_preserves_stride_colour_and_input_during_a_pending_read() {
    let (viewer, mut peer, _retire) = viewer(true);
    let peer_work = async {
        viewer.clone().press(65).await.unwrap();
        viewer.clone().switch_windows().await.unwrap();
        let mut expected = input::encode(Input::Press(65)).unwrap();
        expected.extend(input::encode(Input::SwitchWindows).unwrap());
        viewer.clone().send_terminal_shortcut().await.unwrap();
        expected.extend(input::encode(Input::TerminalShortcut).unwrap());
        assert!(viewer.clone().move_pointer(8, 0).await.is_err());
        viewer.clone().move_pointer(7, 2).await.unwrap();
        expected.extend(input::encode(Input::MovePointer { x: 7, y: 2 }).unwrap());
        let mut recv = vec![0; expected.len()];
        peer.read_exact(&mut recv).await.unwrap();
        assert_eq!(recv, expected);
        peer.write_all(&bitmap()).await.unwrap();
    };
    let (frame, ()) = tokio::join!(viewer.clone().next_frame(), peer_work);
    let frame = frame.unwrap();
    assert_eq!(frame.len(), 1);
    let r = &frame[0];
    assert_eq!((r.x, r.y, r.width, r.height), (2, 1, 2, 2));
    assert_eq!(
        r.bgra,
        [7, 8, 9, 255, 10, 11, 12, 255, 1, 2, 3, 255, 4, 5, 6, 255]
    );
    viewer.disconnect();
    assert!(!viewer.connected());
}

#[tokio::test]
async fn view_only_idle_partial_and_retirement_never_send_input() {
    let (viewer, mut peer, retire) = viewer(false);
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
    assert!(viewer.clone().next_frame().await.unwrap().is_empty());
    peer.write_all(&bitmap()[..6]).await.unwrap();
    let (result, ()) = tokio::join!(viewer.clone().next_frame(), async {
        tokio::task::yield_now().await;
        retire.send(()).unwrap();
    });
    assert!(matches!(result, Err(Offline)) && !viewer.connected());
    let mut bytes = Vec::new();
    peer.read_to_end(&mut bytes).await.unwrap();
    assert!(bytes.is_empty());
}

#[cfg(target_os = "linux")]
mod tls;

#[tokio::test]
async fn slow_path_accepts_concatenated_bitmap_rows_with_shared_bounds() {
    use ironrdp::pdu::{
        mcs::SendDataIndication,
        rdp::{
            client_info::CompressionType,
            headers::{
                CompressionFlags, ShareControlHeader, ShareControlPdu, ShareDataHeader,
                ShareDataPdu, StreamPriority,
            },
        },
    };
    let frame = encode_vec(&ShareControlHeader {
        pdu_source: 1001,
        share_id: 1,
        share_control_pdu: ShareControlPdu::Data(ShareDataHeader {
            stream_priority: StreamPriority::Medium,
            compression_flags: CompressionFlags::empty(),
            compression_type: CompressionType::K64,
            share_data_pdu: ShareDataPdu::Update(bitmap()[5..].to_vec()),
        }),
    })
    .unwrap();
    let packet = encode_vec(&X224(SendDataIndication {
        initiator_id: 1001,
        channel_id: 1003,
        user_data: frame.repeat(2).into(),
    }))
    .unwrap();
    let (viewer, mut peer, _retire) = viewer(false);
    peer.write_all(&packet).await.unwrap();
    let frame = viewer.clone().next_frame().await.unwrap();
    assert_eq!(frame.len(), 1);
    assert_eq!(
        frame[0].bgra,
        [7, 8, 9, 255, 10, 11, 12, 255, 1, 2, 3, 255, 4, 5, 6, 255]
    );
    viewer.disconnect();
}

#[tokio::test]
async fn split_fast_path_header_reaches_the_same_decoder() {
    let (viewer, mut peer, _retire) = viewer(false);
    let raw = bitmap();
    let (first, last) = raw[5..].split_at(13);
    for (kind, data) in [(0x21, first), (0x11, last)] {
        let n = u8::try_from(data.len()).unwrap();
        peer.write_all(&[0, n + 5, kind, n, 0]).await.unwrap();
        peer.write_all(data).await.unwrap();
    }
    let frame = viewer.clone().next_frame().await.unwrap();
    assert_eq!(frame.len(), 1);
    assert_eq!(
        frame[0].bgra,
        [7, 8, 9, 255, 10, 11, 12, 255, 1, 2, 3, 255, 4, 5, 6, 255]
    );
    viewer.disconnect();
}

#[tokio::test]
async fn typed_text_is_unicode_only_even_across_fast_path_message_boundaries() {
    use ironrdp::core::{ReadCursor, decode_cursor};
    let (viewer, mut peer, _retire) = viewer(true);
    assert!(viewer.clone().type_text(b"no\n".to_vec()).await.is_err());
    let text = format!("A界{}", "😀".repeat(126));
    viewer.clone().type_text(text.into_bytes()).await.unwrap();
    viewer.disconnect();
    let mut bytes = Vec::new();
    peer.read_to_end(&mut bytes).await.unwrap();

    let mut cursor = ReadCursor::new(&bytes);
    let mut observed = Vec::new();
    while !cursor.is_empty() {
        let input = decode_cursor::<FastPathInput>(&mut cursor).unwrap();
        observed.extend_from_slice(input.input_events());
    }
    let down = |unit| Event::UnicodeKeyboardEvent(Key::empty(), unit);
    let up = |unit| Event::UnicodeKeyboardEvent(Key::RELEASE, unit);
    assert_eq!(
        &observed[..4],
        &[down(65), up(65), down(0x754c), up(0x754c)]
    );
    assert_eq!(observed.len(), 4 + 126 * 4);
    for pair in observed[4..].as_chunks::<4>().0 {
        assert_eq!(pair, &[down(0xd83d), down(0xde00), up(0xde00), up(0xd83d)]);
    }
}

#[test]
fn only_advertised_input_can_be_used() {
    assert_eq!(
        controls(InputFlags::empty(), false).unwrap(),
        Controls::ViewOnly
    );
    assert!(controls(InputFlags::UNICODE, true).is_err());
    for flag in [InputFlags::FASTPATH_INPUT, InputFlags::FASTPATH_INPUT_2] {
        assert_eq!(controls(flag, true).unwrap(), Controls::Keys);
        assert_eq!(
            controls(flag | InputFlags::UNICODE, true).unwrap(),
            Controls::Text
        );
    }
}
