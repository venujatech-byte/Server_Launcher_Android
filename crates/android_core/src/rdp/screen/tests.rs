use super::*;
use crate::rdp::tests::bitmap_at;
use bytes::BytesMut;
use std::{hint::black_box, time::Instant as HostClock};
use tokio::io::{duplex, sink};

fn area(x: u16, y: u16) -> Area {
    Area {
        left: x,
        top: y,
        right: x + 1,
        bottom: y + 1,
    }
}

async fn buffered(
    width: u16,
    height: u16,
    samples: &[(u16, u16)],
) -> (DecodedImage, Vec<DesktopRect>) {
    let mut wire = BytesMut::new();
    for &(x, y) in samples {
        wire.extend_from_slice(&bitmap_at(x, y));
    }
    // Exactly the already-buffered production path, without depending on a
    // particular socket chunk size for which two complete frames coalesce.
    let (client, _peer) = duplex(128);
    let mut reader = TokioFramed::new_with_leftover(client, wire);
    let writer = Mutex::new(TokioFramed::new(sink()));
    let mut stage = ActiveStageBuilder {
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
    let mut image = DecodedImage::new(PixelFormat::BgrA32, width, height);
    let mut bounds = Bounds::new(1003);
    let result = update(
        &mut reader,
        &writer,
        &mut stage,
        &mut image,
        &mut bounds,
        false,
        None,
    )
    .await
    .unwrap();
    assert!(
        reader.peek().is_empty(),
        "all selected synthetic PDUs belong to one batch"
    );
    (image, result)
}

fn composited(rects: &[DesktopRect], width: u16, height: u16) -> Vec<u8> {
    let stride = usize::from(width) * 4;
    let mut visible = vec![0_u8; stride * usize::from(height)];
    for alpha in visible.iter_mut().skip(3).step_by(4) {
        *alpha = 255;
    }
    for rect in rects {
        let row_bytes = usize::from(rect.width) * 4;
        let left = usize::from(rect.x) * 4;
        for (offset, row) in rect.bgra.chunks_exact(row_bytes).enumerate() {
            let start = (usize::from(rect.y) + offset) * stride + left;
            visible[start..start + row_bytes].copy_from_slice(row);
        }
    }
    visible
}

fn bytes(rects: &[DesktopRect]) -> usize {
    rects.iter().map(|r| r.bgra.len()).sum()
}

#[tokio::test]
async fn buffered_sparse_actual_bitmaps_pack_two_small_regions_with_identical_output() {
    let (w, h) = (1280, 720);
    let (image, packed) = buffered(w, h, &[(0, 0), (w - 2, h - 2)]).await;
    let (first, second) = (area(0, 0), area(w - 2, h - 2));
    let old = Damage::Union(first.union(&second));
    let legacy = old.clone().pack(&image); // The original selector, same decoded image and input.
    assert_eq!(packed.len(), 2);
    assert_eq!(
        (packed[0].x, packed[0].y, packed[1].x, packed[1].y),
        (0, 0, w - 2, h - 2)
    );
    assert_eq!(
        packed[0].bgra,
        [7, 8, 9, 255, 10, 11, 12, 255, 1, 2, 3, 255, 4, 5, 6, 255]
    );
    assert_eq!(packed[1].bgra, packed[0].bgra);
    assert_eq!((bytes(&legacy), bytes(&packed)), (3_686_400, 32));
    assert!(composited(&legacy, w, h) == composited(&packed, w, h));
    println!(
        "RDP 1280×720 sparse pair: legacy {} BGRA bytes; packed {}; complete output identical",
        bytes(&legacy),
        bytes(&packed)
    );
    if std::env::var_os("SL_RDP_DAMAGE_BENCH").is_some() {
        compare_pack_time(&image, old, Damage::Sparse(first, second));
    }
}

#[tokio::test]
async fn same_union_and_payload_for_single_overlap_adjacent_and_three() {
    let cases: &[&[(u16, u16)]] = &[
        &[(3, 4)],
        &[(2, 2), (3, 3)],             // Overlap.
        &[(0, 0), (2, 0)],             // Adjacent, no gap.
        &[(0, 0), (3, 0)],             // Disjoint but not sparse enough.
        &[(0, 0), (62, 46), (30, 20)], // A third settles the existing union.
    ];
    for sample in cases {
        let (image, packed) = buffered(64, 48, sample).await;
        let legacy = pixels(
            &image,
            Area::union_all(&sample.iter().map(|&(x, y)| area(x, y)).collect::<Vec<_>>()),
        );
        assert_eq!(packed.len(), 1);
        let actual = &packed[0];
        assert_eq!(
            (actual.x, actual.y, actual.width, actual.height),
            (legacy.x, legacy.y, legacy.width, legacy.height)
        );
        assert_eq!(actual.bgra, legacy.bgra);
    }
    let image = DecodedImage::new(PixelFormat::BgrA32, 8, 8);
    assert!(Damage::Empty.pack(&image).is_empty());
}

// Opt-in host-only measurement; never a CI timing assertion or device FPS claim.
// Both paths allocate and free their results in alternating order on the same decoded input.
fn compare_pack_time(image: &DecodedImage, old: Damage, sparse: Damage) {
    let paths = [old, sparse];
    let mut samples = [Vec::with_capacity(64), Vec::with_capacity(64)];
    for iteration in 0..72 {
        for index in [iteration % 2, 1 - (iteration % 2)] {
            let start = HostClock::now();
            let payload = black_box(paths[index].clone().pack(black_box(image)));
            drop(payload);
            let ns = start.elapsed().as_nanos();
            if iteration >= 8 {
                samples[index].push(ns);
            }
        }
    }
    for (label, times) in ["legacy union", "sparse pair"]
        .into_iter()
        .zip(&mut samples)
    {
        times.sort_unstable();
        println!(
            "host packing {label}: median {} ns, p95 {} ns, 64 paired trials",
            times[32], times[60]
        );
    }
}
