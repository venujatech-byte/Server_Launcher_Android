//! Only reviewed RDP image previews get a larger CLIPRDR cap. A
//! preflight on their exact MCS channel ID runs before reassembly.
use super::{Backend, Failed, ReceiptState, Result, image::MESSAGE_LIMIT, offer::validate_control};
use crate::{desktop::clipboard::ImageProgress, rdp::SVC_LIMIT};
use ironrdp::{
    cliprdr::CliprdrClient,
    core::{ReadCursor, decode_cursor},
    pdu::{
        PduResult,
        gcc::{ChannelName, ChannelOptions},
        rdp::vc::{ChannelControlFlags as Flags, ChannelPduHeader},
    },
    svc::{CompressionCondition, SvcClientProcessor, SvcMessage, SvcProcessor},
};
use std::{
    fmt, ptr,
    sync::{Arc, Weak},
};

// MS-RDPECLIP 2.2.5.2: successful Format Data Response, not a file PDU.
const FORMAT_DATA_RESPONSE: [u8; 2] = 5_u16.to_le_bytes();
const RESPONSE_OK: [u8; 2] = 1_u16.to_le_bytes();
const CLIP_HEADER: usize = 8;
const NOTIFY_INTERVAL: u32 = 64 * 1024;

fn response_size(payload: &[u8], declared: usize) -> Option<u32> {
    if !payload.starts_with(&FORMAT_DATA_RESPONSE)
        || payload.get(2..4) != Some(RESPONSE_OK.as_slice())
    {
        return None;
    }
    let data_len = u32::from_le_bytes(*payload.get(4..8)?.first_chunk()?);
    (usize::try_from(data_len).ok()? == declared.checked_sub(CLIP_HEADER)?).then_some(data_len)
}

// Only accepted intermediate body bytes are visible. Never retain image data,
// claim decode success, or invent a total for short/ambiguous first fragments.
struct Sequence {
    owner: Weak<ImageProgress>,
    total: u32,
    received: u32,
    last_notice: u32,
}

pub(in crate::rdp) struct ProgressSample {
    owner: Weak<ImageProgress>,
    counts: (u32, u32),
}

impl ProgressSample {
    pub(in crate::rdp) fn publish(self) {
        if let Some(owner) = self.owner.upgrade() {
            let _ = owner.send(self.counts);
        }
    }
}

fn count(
    sequence: &mut Option<Sequence>,
    current: Option<&Arc<ImageProgress>>,
    payload: &[u8],
    declared: usize,
    first: bool,
    last: bool,
) -> Option<ProgressSample> {
    let previous = sequence.take();
    if last {
        // The original result wins this race and owns decoding and errors.
        return None;
    }
    let current = current?;
    let mut next = if first {
        Sequence {
            owner: Arc::downgrade(current),
            total: response_size(payload, declared)?,
            received: u32::try_from(payload.len().checked_sub(CLIP_HEADER)?).ok()?,
            last_notice: 0,
        }
    } else {
        let mut previous = previous?;
        if !ptr::eq(previous.owner.as_ptr(), Arc::as_ptr(current))
            || usize::try_from(previous.total)
                .ok()?
                .checked_add(CLIP_HEADER)?
                != declared
        {
            return None;
        }
        previous.received = previous
            .received
            .checked_add(u32::try_from(payload.len()).ok()?)?;
        previous
    };
    if next.received >= next.total {
        return None;
    }
    let sample = if next.received > 0
        && (next.last_notice == 0 || next.received - next.last_notice >= NOTIFY_INTERVAL)
    {
        next.last_notice = next.received;
        Some(ProgressSample {
            owner: next.owner.clone(),
            counts: (next.received, next.total),
        })
    } else {
        None
    };
    *sequence = Some(next);
    sample
}

pub(super) struct Channel {
    pub(super) client: CliprdrClient,
    fragmented: bool,
    offering: bool,
    sequence: Option<Sequence>,
}

impl Channel {
    pub(super) fn new(client: CliprdrClient, offering: bool) -> Self {
        Self {
            client,
            fragmented: false,
            offering,
            sequence: None,
        }
    }

    // Do not raise the parser limit for any other message. A slower or
    // missing peer cannot reserve arbitrary memory before a reviewed request.
    pub(super) fn inspect(&mut self, bytes: &[u8]) -> Result<Option<ProgressSample>> {
        let mut cursor = ReadCursor::new(bytes);
        let header: ChannelPduHeader = decode_cursor(&mut cursor).map_err(|_| Failed)?;
        let declared = usize::try_from(header.length).map_err(|_| Failed)?;
        let payload = cursor.remaining();
        let first = header.flags.contains(Flags::FLAG_FIRST);
        let last = header.flags.contains(Flags::FLAG_LAST);
        let start = first || !last && !self.fragmented;
        if header
            .flags
            .intersects(Flags::PACKET_COMPRESSED | Flags::PACKET_FLUSHED | Flags::PACKET_AT_FRONT)
            || declared > MESSAGE_LIMIT
        {
            return Err(Failed);
        }
        let state = self
            .client
            .downcast_backend_mut::<Backend>()
            .ok_or(Failed)?;
        let large = declared > SVC_LIMIT;
        if large
            && !matches!(&state.receiving, Some(ReceiptState::Image(tx)) if !tx.reply.is_closed())
        {
            return Err(Failed);
        }
        if start {
            let kind = payload.get(..2).ok_or(Failed)?;
            if large {
                // On the first fragment, admit only this exact declared response.
                // The pinned assembler validates sequence identity and total size.
                if response_size(payload, declared).is_none() {
                    return Err(Failed);
                }
            } else if first && !last && kind == FORMAT_DATA_RESPONSE && state.receiving.is_none() {
                // An unsolicited partial response must not become a later
                // user request's untagged reply merely by finishing late.
                return Err(Failed);
            }
        }
        self.fragmented = !last && (first || self.fragmented);
        let owner = match &state.receiving {
            Some(ReceiptState::Image(tx)) if !tx.reply.is_closed() => tx.progress.as_ref(),
            _ => None,
        };
        Ok(count(
            &mut self.sequence,
            owner,
            payload,
            declared,
            first,
            last,
        ))
    }
}

impl fmt::Debug for Channel {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("Reviewed image clipboard")
    }
}

ironrdp::core::impl_as_any!(Channel);
impl SvcClientProcessor for Channel {}
impl SvcProcessor for Channel {
    fn channel_name(&self) -> ChannelName {
        self.client.channel_name()
    }
    fn compression_condition(&self) -> CompressionCondition {
        self.client.compression_condition()
    }
    fn channel_options(&self) -> ChannelOptions {
        self.client.channel_options()
    }
    fn max_message_size(&self) -> Option<usize> {
        (!self.offering).then_some(MESSAGE_LIMIT)
    }
    fn message_context(&self) -> Option<u64> {
        self.client.message_context()
    }
    fn start(&mut self) -> PduResult<Vec<SvcMessage>> {
        self.client.start()
    }
    fn process(&mut self, payload: &[u8]) -> PduResult<Vec<SvcMessage>> {
        if self.offering {
            validate_control(payload)?;
        }
        self.client.process(payload)
    }
    fn process_with_context(&mut self, context: u64, payload: &[u8]) -> PduResult<Vec<SvcMessage>> {
        if self.offering {
            validate_control(payload)?;
        }
        self.client.process_with_context(context, payload)
    }
}
