//! Read only TS_UPDATE_BITMAP_DATA and TS_BITMAP_DATA descriptors before
//! expansion. Track at most one 18-byte header across Fast-Path fragments.
//! cbLength includes optional compression headers, so payloads are skipped
//! uniformly without making another bitmap buffer.
use super::{Failed, Result, Size};
use crate::desktop::MAX_PIXELS;

#[derive(Default)]
pub(super) struct Bitmap {
    header: [u8; 18],
    filled: usize,
    remaining: Option<u16>,
    skip: usize,
    pixels: usize,
}

impl Bitmap {
    pub(super) fn inspect(
        &mut self,
        mut bytes: &[u8],
        last: bool,
        budget: &mut usize,
    ) -> Result<()> {
        while !bytes.is_empty() {
            let skipped = self.skip.min(bytes.len());
            bytes = &bytes[skipped..];
            self.skip -= skipped;
            if bytes.is_empty() {
                break;
            }
            let need = if self.remaining.is_none() {
                4
            } else {
                self.header.len()
            };
            let take = (need - self.filled).min(bytes.len());
            self.header[self.filled..self.filled + take].copy_from_slice(&bytes[..take]);
            self.filled += take;
            bytes = &bytes[take..];
            if self.filled != need {
                break;
            }
            self.filled = 0;
            let field = |i: usize| u16::from_le_bytes([self.header[i], self.header[i + 1]]);
            if let Some(count) = self.remaining {
                self.remaining = Some(count.checked_sub(1).ok_or(Failed)?);
                // Size of the *source*, not the cropped destination. A padded
                // source scanline is legal and still has to fit in memory.
                let Size(width, height) = Size::checked(field(8), field(10))?;
                self.pixels += usize::from(width) * usize::from(height);
                if self.pixels > MAX_PIXELS {
                    return Err(Failed);
                }
                self.skip = usize::from(field(16));
            } else {
                let count = field(2);
                if field(0) & 1 == 0 || count > 4096 {
                    return Err(Failed);
                }
                self.remaining = Some(count);
            }
        }
        if last {
            if self.filled != 0 || self.remaining != Some(0) || self.skip != 0 {
                return Err(Failed);
            }
            *budget = budget.checked_sub(self.pixels).ok_or(Failed)?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    // A padded 4-pixel source cropped to a 2-pixel destination, for both
    // raw and compressed descriptors. No decoder is called by these tests.
    fn row(compressed: bool) -> Vec<u8> {
        let mut bytes = Vec::new();
        let flags = if compressed { 0x401 } else { 0 };
        for field in [1u16, 1, 0, 0, 1, 0, 4, 1, 16, flags, 8] {
            bytes.extend(field.to_le_bytes());
        }
        bytes.extend([0; 8]);
        bytes
    }

    #[test]
    fn split_descriptors_count_padded_sources_not_display_pixels() {
        for compressed in [false, true] {
            let data = row(compressed);
            for split in 0..=data.len() {
                let mut bounds = Bitmap::default();
                let mut budget = 4;
                bounds.inspect(&data[..split], false, &mut budget).unwrap();
                bounds.inspect(&data[split..], true, &mut budget).unwrap();
                assert_eq!(budget, 0);
            }
            let mut remaining = 7;
            Bitmap::default()
                .inspect(&data, true, &mut remaining)
                .unwrap();
            assert_eq!(remaining, 3);
            assert!(
                Bitmap::default()
                    .inspect(&data, true, &mut remaining)
                    .is_err()
            );
            assert!(
                Bitmap::default()
                    .inspect(&data[..data.len() - 1], true, &mut remaining)
                    .is_err()
            );
        }
    }
}
