use super::*;
use crate::{
    desktop::{Controls, DesktopViewer, Route, Size},
    rdp::{RdpSecurity, options, screen},
};
use ironrdp::{
    connector::AudioPlaybackMode,
    core::encode_vec,
    pdu::{mcs::SendDataIndication, x224::X224},
    rdpsnd::pdu::{
        ServerAudioFormatPdu, ServerAudioOutputPdu as Pdu, TrainingPdu, Version, Wave2Pdu,
    },
    session::ActiveStageBuilder,
};
use ironrdp_tokio::TokioFramed;
use tokio::{
    io::{self, AsyncWriteExt, DuplexStream},
    sync::oneshot,
    time::timeout,
};

#[test]
fn negotiation_is_exact_and_never_enables_capture() {
    let config = options::config(Size(800, 600), RdpSecurity::Nla, false);
    assert_eq!(
        config.audio_playback_mode,
        Some(AudioPlaybackMode::Disabled)
    );
    assert!(!config.enable_audio_capture);
    let queue = Playback::new();
    let mut sink = Sink(queue.clone());
    sink.close(); // This is also called before the first format negotiation.
    assert_eq!(
        sink.choose_formats(&[pcm(44_100, 1), pcm(48_000, 2)]),
        [pcm(48_000, 2)]
    );
    let mut invalid = pcm(48_000, 2);
    invalid.n_block_align = 1;
    assert!(sink.choose_formats(&[invalid]).is_empty());
    sink.wave(&FORMATS[0], 0, Cow::Borrowed(&[0; 4]));
    assert_eq!(queue.latency(), Duration::ZERO);
}

fn viewer() -> (Arc<DesktopViewer>, DuplexStream, oneshot::Sender<()>) {
    let config = options::config(Size(800, 600), RdpSecurity::Nla, true);
    assert_eq!(config.audio_playback_mode, Some(AudioPlaybackMode::Client));
    assert!(!config.enable_audio_capture);
    let mut connector = ClientConnector::new(config, ([127, 0, 0, 1], 0).into());
    let playback = Playback::new();
    attach(&mut connector, playback.clone());
    connector
        .static_channels
        .attach_channel_id(std::any::TypeId::of::<Rdpsnd>(), 1005);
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
    let (retire, retired) = oneshot::channel();
    let (stream, peer) = io::duplex(8192);
    let route = Route::new(Arc::new(|| true));
    let framed = TokioFramed::new(route.guard(stream));
    let size = Size(8, 8);
    let viewer = route
        .run(
            size,
            Controls::ViewOnly,
            None,
            Some(playback),
            async move {
                let _ = retired.await;
            },
            move |requests| screen::serve(framed, stage, size, 1003, None, None, requests),
        )
        .unwrap();
    (viewer, peer, retire)
}

async fn send(peer: &mut DuplexStream, pdu: Pdu<'_>) {
    let payload = encode_vec(&pdu).unwrap();
    let mut chunk = Vec::from((payload.len() as u32).to_le_bytes());
    chunk.extend(3_u32.to_le_bytes()); // FIRST | LAST
    chunk.extend(payload);
    let frame = encode_vec(&X224(SendDataIndication {
        initiator_id: 1001,
        channel_id: 1005,
        user_data: chunk.into(),
    }))
    .unwrap();
    peer.write_all(&frame).await.unwrap();
}

#[tokio::test]
async fn real_static_channel_feeds_only_viewer_pcm_and_stop_releases_idle_pull() {
    timeout(Duration::from_secs(5), async {
        let (viewer, mut peer, _lease) = viewer();
        assert!(
            viewer.audio_available() && !viewer.typing_available() && !viewer.clipboard_available()
        );
        send(
            &mut peer,
            Pdu::AudioFormat(ServerAudioFormatPdu {
                version: Version::V8,
                formats: vec![pcm(48_000, 2)],
            }),
        )
        .await;
        send(
            &mut peer,
            Pdu::Training(TrainingPdu {
                timestamp: 1,
                data: vec![],
            }),
        )
        .await;
        send(
            &mut peer,
            Pdu::Wave2(Wave2Pdu {
                timestamp: 2,
                format_no: 0,
                block_no: 1,
                audio_timestamp: 2,
                data: Cow::Borrowed(&[1, 0, 2, 0, 3, 0, 4, 0]),
            }),
        )
        .await;
        let (pcm, frame) = tokio::join!(viewer.clone().next_audio(), viewer.clone().next_frame());
        let pcm = pcm.unwrap();
        assert_eq!((pcm.rate, pcm.channels), (48_000, 2));
        assert_eq!(pcm.bytes, [1, 0, 2, 0, 3, 0, 4, 0]);
        assert!(frame.unwrap().is_empty());
        let (idle, ()) =
            tokio::join!(biased; viewer.clone().next_audio(),async { viewer.stop_audio() });
        assert!(idle.is_none() && !viewer.audio_available());
        assert!(viewer.connected());
    })
    .await
    .unwrap();
}

#[tokio::test]
async fn disconnect_and_lease_retirement_release_pending_audio() {
    for disconnect in [false, true] {
        let (viewer, _peer, retire) = viewer();
        let events = async {
            assert!(viewer.clone().next_audio().await.is_none()); // concurrent second pull
            if disconnect {
                viewer.disconnect();
            } else {
                retire.send(()).unwrap();
            }
        };
        let result = timeout(Duration::from_secs(2), async {
            tokio::join!(biased; viewer.clone().next_audio(),events)
        })
        .await
        .unwrap();
        assert!(result.0.is_none() && !viewer.audio_available());
    }
}
