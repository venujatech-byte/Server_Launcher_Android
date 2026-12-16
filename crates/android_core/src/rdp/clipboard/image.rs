//! Small, opaque CF_DIB subset for the optional RDP image preview candidate.
//! No file envelope, palette, profile, compression, or inferred format.
use crate::desktop::clipboard::IncomingImage;
use zeroize::Zeroizing;

pub(super) const MESSAGE_LIMIT: usize = 4 * 1024 * 1024;
const FORMAT_RESPONSE_HEADER: usize = 8;
const INFO_HEADER: usize = 40;
const MAX_EDGE: u16 = 2048;
const MAX_PIXELS: usize = 1_000_000;

fn field<const N: usize>(bytes: &[u8], offset: usize) -> Option<[u8; N]> {
    bytes.get(offset..offset + N)?.try_into().ok()
}

pub(super) fn decode(bytes: &[u8]) -> Option<IncomingImage> {
    if bytes.len() > MESSAGE_LIMIT - FORMAT_RESPONSE_HEADER
        || u32::from_le_bytes(field(bytes, 0)?) != INFO_HEADER as u32
        || u16::from_le_bytes(field(bytes, 12)?) != 1
        || u32::from_le_bytes(field(bytes, 16)?) != 0 // BI_RGB
        || u32::from_le_bytes(field(bytes, 32)?) != 0 // No color table.
        || u32::from_le_bytes(field(bytes, 36)?) != 0
    {
        return None;
    }
    let width = u16::try_from(i32::from_le_bytes(field(bytes, 4)?)).ok()?;
    let signed_height = i32::from_le_bytes(field(bytes, 8)?);
    let height = u16::try_from(signed_height.unsigned_abs()).ok()?;
    if !(1..=MAX_EDGE).contains(&width) || !(1..=MAX_EDGE).contains(&height) {
        return None;
    }
    let total = usize::from(width).checked_mul(usize::from(height))?;
    if total > MAX_PIXELS {
        return None;
    }
    let bpp = match u16::from_le_bytes(field(bytes, 14)?) {
        24 => 3,
        32 => 4,
        _ => return None,
    };
    let row_bytes = usize::from(width).checked_mul(bpp)?;
    let stride = row_bytes.checked_add(3)? & !3;
    let size = stride.checked_mul(usize::from(height))?;
    let declared_size = usize::try_from(u32::from_le_bytes(field(bytes, 20)?)).ok()?;
    let rows = bytes.get(INFO_HEADER..)?;
    if (declared_size != 0 && declared_size != size) || rows.len() != size {
        return None;
    }

    // One owned canonical pixel buffer. The borrowed wire rows are never copied separately.
    let mut pixels = Zeroizing::new(Vec::new());
    pixels.try_reserve_exact(total.checked_mul(4)?).ok()?;
    for y in 0..usize::from(height) {
        let source = if signed_height < 0 {
            y
        } else {
            usize::from(height) - 1 - y
        };
        let offset = source * stride;
        for pixel in rows[offset..offset + row_bytes].chunks_exact(bpp) {
            pixels.extend_from_slice(&[pixel[0], pixel[1], pixel[2], 255]);
        }
    }
    Some(IncomingImage {
        width,
        height,
        pixels,
    })
}

// Spec-derived color swatches, not captured clipboard data.
#[cfg(test)]
pub(super) const TOP_DOWN: &[u8] = &[
    0x28, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0xff, 0xff, 0xff, 0xff, 0x01, 0x00, 0x20, 0x00,
    0x00, 0x00, 0x00, 0x00, 0x08, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
    0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xff, 0x00, 0x00, 0xff, 0x00, 0x00,
];

#[cfg(test)]
pub(super) const BOTTOM_UP: &[u8] = &[
    0x28, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x01, 0x00, 0x18, 0x00,
    0x00, 0x00, 0x00, 0x00, 0x10, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
    0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xff, 0x00, 0x00, 0xff, 0xff, 0xff, 0x00, 0x00,
    0x00, 0x00, 0xff, 0x00, 0xff, 0x00, 0x00, 0x00,
];

#[test]
fn supported_rows_are_padded_or_reversed_without_losing_colors() {
    let first = decode(TOP_DOWN).unwrap();
    assert_eq!((first.width, first.height), (2, 1));
    assert_eq!(first.pixels.as_slice(), [0, 0, 255, 255, 0, 255, 0, 255]);
    let second = decode(BOTTOM_UP).unwrap();
    assert_eq!((second.width, second.height), (2, 2));
    assert_eq!(
        second.pixels.as_slice(),
        [
            0, 0, 255, 255, 0, 255, 0, 255, 255, 0, 0, 255, 255, 255, 255, 255,
        ]
    );
}

#[test]
fn only_complete_supported_geometry_and_rows_are_accepted() {
    for end in 0..BOTTOM_UP.len() {
        assert!(decode(&BOTTOM_UP[..end]).is_none());
    }
    let mut extra = TOP_DOWN.to_vec();
    extra.push(0);
    assert!(decode(&extra).is_none());
    // Fixed changes to the known swatch: no arbitrary decoded content.
    for (offset, bytes) in [
        (0, 124_u32.to_le_bytes()), // A V5 header is a different subset.
        (4, 2049_u32.to_le_bytes()),
        (8, i32::MIN.to_le_bytes()),
        (12, [2, 0, 32, 0]),
        (14, [16, 0, 0, 0]),
        (16, 3_u32.to_le_bytes()), // Bitfields are not BI_RGB.
        (20, 9_u32.to_le_bytes()),
        (32, 1_u32.to_le_bytes()),
    ] {
        let mut bad = TOP_DOWN.to_vec();
        bad[offset..offset + bytes.len()].copy_from_slice(&bytes);
        assert!(decode(&bad).is_none());
    }
    let mut inferred = TOP_DOWN.to_vec();
    inferred[20..24].fill(0);
    assert!(decode(&inferred).is_some());
}
