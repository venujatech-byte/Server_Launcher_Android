//! Only reviewed RDP image previews get a larger CLIPRDR cap. A
//! preflight on their exact MCS channel ID runs before reassembly.
use super::{Backend, Failed, ReceiptState, Result, image::MESSAGE_LIMIT, offer::validate_control};
use crate::rdp::SVC_LIMIT;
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
use std::fmt;

// MS-RDPECLIP 2.2.5.2: successful Format Data Response, not a file PDU.
const FORMAT_DATA_RESPONSE: [u8; 2] = 5_u16.to_le_bytes();
const RESPONSE_OK: [u8; 2] = 1_u16.to_le_bytes();

pub(super) struct Channel {
    pub(super) client: CliprdrClient,
    fragmented: bool,
    offering: bool,
}

impl Channel {
    pub(super) fn new(client: CliprdrClient, offering: bool) -> Self {
        Self {
            client,
            fragmented: false,
            offering,
        }
    }

    // Do not raise the parser limit for any other message. A slower or
    // missing peer cannot reserve arbitrary memory before a reviewed request.
    pub(super) fn inspect(&mut self, bytes: &[u8]) -> Result<()> {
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
        if large && !matches!(&state.receiving, Some(ReceiptState::Image(tx)) if !tx.is_closed()) {
            return Err(Failed);
        }
        if start {
            let kind = payload.get(..2).ok_or(Failed)?;
            if large {
                // On the first fragment, admit only this exact declared response.
                // The pinned assembler validates sequence identity and total size.
                let data_len: [u8; 4] = payload
                    .get(4..8)
                    .ok_or(Failed)?
                    .try_into()
                    .map_err(|_| Failed)?;
                if kind != FORMAT_DATA_RESPONSE
                    || payload.get(2..4) != Some(RESPONSE_OK.as_slice())
                    || usize::try_from(u32::from_le_bytes(data_len)).ok() != declared.checked_sub(8)
                {
                    return Err(Failed);
                }
            } else if first && !last && kind == FORMAT_DATA_RESPONSE && state.receiving.is_none() {
                // An unsolicited partial response must not become a later
                // user request's untagged reply merely by finishing late.
                return Err(Failed);
            }
        }
        self.fragmented = !last && (first || self.fragmented);
        Ok(())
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
