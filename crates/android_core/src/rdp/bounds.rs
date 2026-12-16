//! Validate declared source sizes and per-message limits before processing
//! either Fast-Path or slow-path output. No bulk compression is negotiated.
use super::{Failed, Offline, Result, bitmap::Bitmap, clipboard::AccountProof};
use crate::desktop::MAX_PIXELS;
use ironrdp::{
    core::{ReadCursor, decode_cursor},
    pdu::{
        Action,
        fast_path::{FastPathHeader, FastPathUpdatePdu, Fragmentation, UpdateCode},
        mcs::{SendDataIndicationCtx, decode_send_data_indication},
        rdp::headers::{IoChannelPdu, ShareDataPdu, decode_io_channel},
    },
};
use tokio::time::{Duration, Instant};

const MAX_FRAGMENTED: usize = 4 * 1024 * 1024;

struct Partial {
    code: UpdateCode,
    length: usize,
    start: Instant,
    bitmap: Bitmap,
}

pub(super) enum OfferProof {
    Verified(u32),
    Revoked,
}

pub(super) struct Bounds {
    io_channel: u16,
    pending: Option<Partial>,
    offer: Option<AccountProof>,
}

impl Bounds {
    pub(super) fn new(io_channel: u16) -> Self {
        Self {
            io_channel,
            pending: None,
            offer: None,
        }
    }

    pub(super) fn set_offer_account(&mut self, user: String, share_id: u32) {
        self.offer = Some(AccountProof::new(user, share_id));
    }

    pub(super) fn check_time(&self) -> Result<()> {
        if self
            .pending
            .as_ref()
            .is_some_and(|p| p.start.elapsed() > Duration::from_secs(15))
        {
            return Err(Offline);
        }
        Ok(())
    }

    pub(super) fn inspect(&mut self, action: Action, bytes: &[u8]) -> Result<Option<OfferProof>> {
        self.check_time()?;
        if action == Action::X224 {
            let before = self.offer.as_ref().and_then(AccountProof::verified);
            slow(self.io_channel, bytes, self.offer.as_mut())?;
            let after = self.offer.as_ref().and_then(AccountProof::verified);
            return Ok((before != after).then_some(match after {
                Some(id) => OfferProof::Verified(id),
                None => OfferProof::Revoked,
            }));
        }
        let mut budget = MAX_PIXELS;
        let mut cursor = ReadCursor::new(bytes);
        let header: FastPathHeader = decode_cursor(&mut cursor).map_err(|_| Failed)?;
        if header.data_length != cursor.remaining().len() {
            return Err(Failed);
        }
        while !cursor.remaining().is_empty() {
            let part: FastPathUpdatePdu<'_> = decode_cursor(&mut cursor).map_err(|_| Failed)?;
            if part.compression_flags.is_some_and(|f| !f.is_empty())
                || part.update_code == UpdateCode::SurfaceCommands
            {
                return Err(Failed);
            }

            let mut update = match (part.fragmentation, self.pending.take()) {
                (Fragmentation::Single | Fragmentation::First, None) => Partial {
                    code: part.update_code,
                    length: 0,
                    start: Instant::now(),
                    bitmap: Bitmap::default(),
                },
                (Fragmentation::Next | Fragmentation::Last, Some(p))
                    if p.code == part.update_code =>
                {
                    p
                }
                _ => return Err(Failed),
            };
            update.length += part.data.len();
            if update.length > MAX_FRAGMENTED {
                return Err(Failed);
            }
            let last = matches!(
                part.fragmentation,
                Fragmentation::Single | Fragmentation::Last
            );
            if update.code == UpdateCode::Bitmap {
                update.bitmap.inspect(part.data, last, &mut budget)?;
            }
            if !last {
                self.pending = Some(update);
            }
        }
        Ok(None)
    }
}

fn slow(io_channel: u16, bytes: &[u8], mut offer: Option<&mut AccountProof>) -> Result<()> {
    let Ok(ctx) = decode_send_data_indication(bytes) else {
        return Ok(()); // Let the stage handle an MCS disconnect.
    };
    if ctx.channel_id != io_channel {
        return Ok(());
    }
    let mut budget = MAX_PIXELS;
    let mut data = ctx.user_data;
    while !data.is_empty() {
        // Multiple Share Control PDUs can share one MCS indication.
        let length = usize::from(u16::from_le_bytes(*data.first_chunk().ok_or(Failed)?));
        if length < 6 {
            return Err(Failed);
        }
        let (user_data, rest) = data.split_at_checked(length).ok_or(Failed)?;
        data = rest;
        let io =
            decode_io_channel(SendDataIndicationCtx { user_data, ..ctx }).map_err(|_| Failed)?;
        if let IoChannelPdu::Data(details) = io {
            match details.pdu {
                ShareDataPdu::Update(update) if update.starts_with(&[1, 0]) => {
                    Bitmap::default().inspect(&update, true, &mut budget)?;
                }
                ShareDataPdu::SaveSessionInfo(info) => {
                    if let Some(offer) = &mut offer {
                        offer.observe(details.share_id, &info.info_data);
                    }
                }
                ShareDataPdu::Compressed { .. } => return Err(Failed),
                _ => {}
            }
        }
    }
    Ok(())
}

#[test]
fn oversized_incomplete_and_orphan_fragments_stop_before_reassembly() {
    let mut bounds = Bounds::new(1003);
    let mut data = [0, 6, 0x31, 1, 0, 0];
    assert!(bounds.inspect(Action::FastPath, &data).is_err());
    data[2] = 0x21;
    bounds.inspect(Action::FastPath, &data).unwrap();
    bounds.pending.as_mut().unwrap().start -= Duration::from_secs(16);
    assert!(bounds.check_time().is_err());
    let pending = bounds.pending.as_mut().unwrap();
    pending.start = Instant::now();
    pending.length = MAX_FRAGMENTED;
    data[2] = 0x11;
    assert!(bounds.inspect(Action::FastPath, &data).is_err());
}
