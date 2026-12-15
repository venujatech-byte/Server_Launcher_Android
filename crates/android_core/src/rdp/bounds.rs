//! IronRDP bounds wire PDUs, but a Fast-Path update can span many PDUs.
//! Bound the reassembled input before handing fragments to its decoder.
use super::{Failed, Offline, Result};
use ironrdp::{
    core::{ReadCursor, decode_cursor},
    pdu::fast_path::{FastPathHeader, FastPathUpdatePdu, Fragmentation},
};
use tokio::time::{Duration, Instant};

const MAX_FRAGMENTED: usize = 4 * 1024 * 1024;

#[derive(Default)]
pub(super) struct Fragments(Option<(usize, Instant)>);

impl Fragments {
    pub(super) fn check_time(&self) -> Result<()> {
        if self
            .0
            .is_some_and(|(_, start)| start.elapsed() > Duration::from_secs(15))
        {
            return Err(Offline);
        }
        Ok(())
    }

    pub(super) fn inspect(&mut self, bytes: &[u8]) -> Result<()> {
        let mut cursor = ReadCursor::new(bytes);
        let header: FastPathHeader = decode_cursor(&mut cursor).map_err(|_| Failed)?;
        if header.data_length != cursor.remaining().len() {
            return Err(Failed);
        }
        while !cursor.remaining().is_empty() {
            let part: FastPathUpdatePdu<'_> = decode_cursor(&mut cursor).map_err(|_| Failed)?;
            // Bulk compression was not negotiated. Bitmap compression is
            // independent and decoded by IronRDP.
            if part.compression_flags.is_some_and(|f| !f.is_empty()) {
                return Err(Failed);
            }
            let len = part.data.len();
            self.0 = match (part.fragmentation, self.0) {
                (Fragmentation::Single, None) => None,
                (Fragmentation::First, None) => Some((len, Instant::now())),
                (Fragmentation::Next | Fragmentation::Last, Some((previous, start)))
                    if previous + len <= MAX_FRAGMENTED =>
                {
                    (part.fragmentation == Fragmentation::Next).then_some((previous + len, start))
                }
                _ => return Err(Failed),
            };
        }
        Ok(())
    }
}

#[test]
fn oversized_incomplete_and_orphan_fragments_stop_before_reassembly() {
    let mut budget = Fragments::default();
    // Each update carries one byte; only a valid First opens the budget.
    let mut data = [0, 6, 0x31, 1, 0, 0];
    assert!(budget.inspect(&data).is_err());
    data[2] = 0x21;
    budget.inspect(&data).unwrap();
    budget.0 = Some((MAX_FRAGMENTED, Instant::now()));
    data[2] = 0x11;
    assert!(budget.inspect(&data).is_err());
    budget.0 = Some((1, Instant::now() - Duration::from_secs(16)));
    assert!(budget.check_time().is_err());
}
