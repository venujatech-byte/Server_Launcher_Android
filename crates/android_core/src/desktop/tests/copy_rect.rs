use super::*;

fn rect(out: &mut Vec<u8>, bounds: [u16; 4], encoding: u32, body: &[u8]) {
    for value in bounds {
        out.extend(value.to_be_bytes());
    }
    out.extend(encoding.to_be_bytes());
    out.extend_from_slice(body);
}

async fn expect_request(peer: &mut DuplexStream, incremental: bool) {
    let mut request = [0; 10];
    peer.read_exact(&mut request).await.unwrap();
    assert_eq!(request, [3, u8::from(incremental), 0, 0, 0, 0, 0, 16, 0, 8]);
}

#[tokio::test]
async fn copyrect_is_off_until_a_full_raw_reply_has_been_delivered() {
    let (viewer, mut peer, _retire) = fixture(false).await;
    peer.write_all(&[2]).await.unwrap();
    assert!(viewer.clone().next_frame().await.unwrap().is_empty());
    expect_request(&mut peer, false).await;
    // The initial non-incremental request is still pending after a bell.
    peer.write_all(&[0, 0, 0, 0]).await.unwrap();
    assert!(viewer.clone().next_frame().await.unwrap().is_empty());

    // A partial rectangle or even tiled coverage is not the required proof.
    peer.write_all(FRAME).await.unwrap();
    assert_eq!(viewer.clone().next_frame().await.unwrap().len(), 1);
    expect_request(&mut peer, true).await;
    let mut tiled = vec![0, 0, 0, 2];
    rect(&mut tiled, [0, 0, 16, 4], 0, &[0; 256]);
    rect(&mut tiled, [0, 4, 16, 4], 0, &[1; 256]);
    peer.write_all(&tiled).await.unwrap();
    assert_eq!(viewer.clone().next_frame().await.unwrap().len(), 2);
    expect_request(&mut peer, true).await;

    let original: Vec<u8> = (0..512).map(|n| (n % 251) as u8).collect();
    let mut full = vec![0, 0, 0, 1];
    rect(&mut full, [0, 0, 16, 8], 0, &original);
    peer.write_all(&full).await.unwrap();
    let base = viewer.clone().next_frame().await.unwrap();
    assert_eq!(base.len(), 1);
    assert!(base[0].copy_from.is_none());
    expect_request(&mut peer, true).await;
    assert!(timeout(Duration::ZERO, peer.read_u8()).await.is_err());

    // One incremental request: scroll seven rows up, then independently paint
    // the newly exposed row. The fallback Raw update has identical content.
    let next_row = [2, 10, 15, 0].repeat(16);
    let mut copy = vec![0, 0, 0, 2];
    let mut raw = copy.clone();
    rect(&mut copy, [0, 0, 16, 7], 1, &[0, 0, 0, 1]);
    rect(&mut raw, [0, 0, 16, 7], 0, &original[64..]);
    for packet in [&mut copy, &mut raw] {
        rect(packet, [0, 7, 16, 1], 0, &next_row);
    }
    assert_eq!((copy.len(), raw.len()), (96, 540));
    peer.write_all(&copy).await.unwrap();
    let delta = viewer.clone().next_frame().await.unwrap();
    let mut negotiation = [0; 12];
    peer.read_exact(&mut negotiation).await.unwrap();
    assert_eq!(negotiation, [2, 0, 0, 2, 0, 0, 0, 1, 0, 0, 0, 0]);
    expect_request(&mut peer, true).await;
    assert_eq!(delta.len(), 2);
    let source = delta[0].copy_from.as_ref().unwrap();
    assert_eq!((source.x, source.y), (0, 1));
    assert!(delta[0].bgra.is_empty() && delta[1].copy_from.is_none());

    peer.write_all(&raw).await.unwrap();
    let fallback = viewer.clone().next_frame().await.unwrap();
    expect_request(&mut peer, true).await; // No repeated preference update.
    for (op, pixels) in delta.iter().zip(&fallback) {
        assert_eq!(
            (op.x, op.y, op.width, op.height),
            (pixels.x, pixels.y, pixels.width, pixels.height)
        );
    }
    assert_eq!(fallback[0].bgra, base[0].bgra[64..]);
    assert_eq!(fallback[1].bgra, delta[1].bgra);
    viewer.disconnect();
}

#[tokio::test]
async fn copyrect_cannot_arrive_during_a_pending_initial_request_or_after_partial_raw() {
    for initial_reply in [&[2][..], FRAME] {
        let (viewer, mut peer, _retire) = fixture(false).await;
        peer.write_all(initial_reply).await.unwrap();
        viewer.clone().next_frame().await.unwrap();
        expect_request(&mut peer, false).await;
        let mut premature = vec![0, 0, 0, 1];
        rect(&mut premature, [0, 0, 1, 1], 1, &[0, 1, 0, 1]);
        peer.write_all(&premature).await.unwrap();
        assert!(matches!(viewer.clone().next_frame().await, Err(Failed)));
        assert!(!viewer.connected());
        let mut rest = Vec::new();
        peer.read_to_end(&mut rest).await.unwrap();
        if initial_reply == FRAME {
            assert_eq!(rest, [3, 1, 0, 0, 0, 0, 0, 16, 0, 8]);
        } else {
            assert!(rest.is_empty());
        }
    }
}

#[tokio::test]
async fn copyrect_requires_valid_source_destination_encoding_and_shared_budget() {
    let size = Size(2048, 1152);
    for (bounds, encoding, source) in [
        ([0, 0, 2, 2], 1, [8, 0, 0, 0]),
        ([0, 0, 2, 2], 1, [0, 0, 0xff, 0xff]),
        ([0xffff, 0, 2, 2], 1, [0, 0, 0, 0]),
        ([0, 0, 0, 1], 1, [0, 0, 0, 0]),
        ([0, 0, 2, 2], 5, [0, 0, 0, 0]),
    ] {
        let mut update = vec![0, 0, 0, 1];
        rect(&mut update, bounds, encoding, &source);
        assert!(matches!(
            protocol::update(&mut &update[..], size, true, None).await,
            Err(Failed)
        ));
    }
    let mut large = vec![0, 0, 0, 2];
    rect(&mut large, [0, 0, 2048, 1152], 1, &[0; 4]);
    rect(&mut large, [0, 0, 1, 1], 0, &[0; 4]);
    assert!(matches!(
        protocol::update(&mut &large[..], size, true, None).await,
        Err(Failed)
    ));
    let mut truncated = vec![0, 0, 0, 1];
    rect(&mut truncated, [0, 0, 2, 2], 1, &[0; 3]);
    assert!(matches!(
        protocol::update(&mut &truncated[..], size, true, None).await,
        Err(Offline)
    ));
}

#[tokio::test]
async fn mixed_raw_and_copy_retain_wire_order_when_the_source_was_updated() {
    let mut update = vec![0, 0, 0, 3];
    rect(&mut update, [1, 2, 1, 1], 0, &[3, 4, 5, 0]);
    rect(&mut update, [3, 4, 1, 1], 1, &[0, 1, 0, 2]);
    rect(&mut update, [0, 1, 1, 1], 1, &[0, 3, 0, 4]);
    let ops = protocol::update(&mut &update[..], Size(16, 8), true, None)
        .await
        .unwrap()
        .unwrap();
    assert_eq!(ops.len(), 3);
    assert_eq!(ops[0].bgra, [3, 4, 5, 255]);
    for pair in ops.windows(2) {
        let source = pair[1].copy_from.as_ref().unwrap();
        assert_eq!((source.x, source.y), (pair[0].x, pair[0].y));
        assert!(pair[1].bgra.is_empty());
    }
}
