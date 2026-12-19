use super::*;

fn cut(bytes: &[u8]) -> Vec<u8> {
    let mut packet = vec![3, 0, 0, 0];
    packet.extend((bytes.len() as u32).to_be_bytes());
    packet.extend(bytes);
    packet
}

#[tokio::test]
async fn only_explicit_text_can_cross_once_without_a_paste_key() {
    let (viewer, mut peer, _retire) = with_clipboard(true, true).await;
    assert!(viewer.clipboard_available());
    peer.write_all(&cut(b"discard")).await.unwrap();
    viewer.clone().next_frame().await.unwrap();
    let mut frame_request = [0; 10];
    peer.read_exact(&mut frame_request).await.unwrap();

    peer.write_all(&cut(b"caf\xe9")).await.unwrap();
    let (received, frame) = tokio::join!(biased;
        viewer.clone().receive_clipboard_text(),
        viewer.clone().next_frame()
    );
    assert_eq!(received.unwrap().unwrap(), "café".as_bytes());
    assert!(frame.unwrap().is_empty());
    peer.write_all(&[2]).await.unwrap(); // Idle bell
    let (sent, frame) = tokio::join!(biased;
        viewer.clone().send_clipboard_text("Aé".as_bytes().to_vec()),
        viewer.clone().next_frame()
    );
    assert!(sent.unwrap() && frame.unwrap().is_empty());
    viewer.disconnect();
    assert!(!viewer.clipboard_available());
    let mut bytes = Vec::new();
    peer.read_to_end(&mut bytes).await.unwrap();
    assert_eq!(bytes, [6, 0, 0, 0, 0, 0, 0, 2, b'A', 0xe9]);
}

#[tokio::test]
async fn explicit_paste_uses_only_paired_keys_and_requires_clipboard_opt_in() {
    let (off, _, _stop) = fixture(true).await;
    assert!(matches!(
        off.clone().paste_remote_clipboard().await,
        Err(Permission)
    ));
    let (viewer, mut peer, _stop) = with_clipboard(true, true).await;
    viewer.clone().paste_remote_clipboard().await.unwrap();
    viewer.disconnect();
    let mut bytes = Vec::new();
    peer.read_to_end(&mut bytes).await.unwrap();
    assert_eq!(
        bytes,
        [
            4, 1, 0, 0, 0, 0, 255, 227, 4, 1, 0, 0, 0, 0, 0, 118, 4, 0, 0, 0, 0, 0, 0, 118, 4, 0,
            0, 0, 0, 0, 255, 227
        ]
    );
}

#[tokio::test]
async fn reject_hidden_oversized_and_unrepresentable_lines_without_replacing_them() {
    let (viewer, mut peer, _retire) = with_clipboard(true, true).await;
    for invalid in [vec![], b"test\n".to_vec(), vec![0xff], vec![b'x'; 4097]] {
        assert!(!viewer.clone().send_clipboard_text(invalid).await.unwrap());
    }
    peer.write_all(&cut(b"invalid\r")).await.unwrap();
    let (received, frame) = tokio::join!(biased;
        viewer.clone().receive_clipboard_text(),
        viewer.clone().next_frame()
    );
    assert!(received.unwrap().is_none() && frame.unwrap().is_empty());
    peer.write_all(&[2]).await.unwrap();
    let (sent, frame) = tokio::join!(biased;
        viewer.clone().send_clipboard_text("界".as_bytes().to_vec()),
        viewer.clone().next_frame()
    );
    assert!(!sent.unwrap() && frame.unwrap().is_empty());
    viewer.disconnect();
    let mut bytes = Vec::new();
    peer.read_to_end(&mut bytes).await.unwrap();
    assert_eq!(bytes, [3, 0, 0, 0, 0, 0, 0, 16, 0, 8]);
}

#[tokio::test]
async fn opt_in_is_distinct_from_input_and_cancellation_retires_the_receipt() {
    let (off, _, _retire) = fixture(true).await;
    assert!(!off.clipboard_available());
    assert!(matches!(
        off.clone().receive_clipboard_text().await,
        Err(Permission)
    ));
    off.disconnect();

    let (viewer, _peer, _stop) = with_clipboard(true, true).await;
    tokio::select! {
        biased;
        _ = viewer.clone().receive_clipboard_text() => panic!("unsolicited receipt"),
        result = viewer.clone().send_clipboard_text(b"busy".to_vec()) => assert!(result.is_err()),
    }
    assert!(!viewer.connected());
    assert!(!viewer.clipboard_available());
}
