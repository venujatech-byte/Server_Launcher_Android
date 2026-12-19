//! Foreground CLIPRDR; one typed request is owned by the ActiveStage.
//! No OS observer, implicit paste or file transfer.
use super::{Failed, Result};
use crate::desktop::clipboard::{Clipboard, ImageReceipt, MAX_CHARS, Receipt, Transfer};
use ironrdp::{
    cliprdr::{
        CliprdrClient,
        backend::CliprdrBackend,
        pdu::{
            ClipboardFormat, ClipboardFormatId, ClipboardGeneralCapabilityFlags as Flags,
            FileContentsRequest, FileContentsResponse, FormatDataRequest, FormatDataResponse,
            LockDataId, OwnedFormatDataResponse,
        },
    },
    connector::ClientConnector,
    session::ActiveStage,
    svc::StaticChannelSet,
};
use std::{
    fmt,
    sync::Arc,
    time::{Duration, Instant},
};
use tokio::sync::oneshot;
use zeroize::Zeroizing;
mod image;
mod image_channel;
mod offer;
pub(super) use offer::AccountProof;
pub(crate) use offer::encode_clipboard_dib;
#[cfg(test)]
mod tests;

const DIB: ClipboardFormatId = ClipboardFormatId(8);
const TEXT: ClipboardFormatId = ClipboardFormatId::CF_UNICODETEXT;
const OFFER_LIFETIME: Duration = Duration::from_secs(30);

pub(super) fn attach(connector: &mut ClientConnector, mailbox: Arc<Clipboard>) {
    connector
        .static_channels
        .set_max_message_size(super::SVC_LIMIT);
    let images = mailbox.images;
    let image_offer = mailbox.image_offer_mode();
    let client = CliprdrClient::new(Box::new(Backend {
        mailbox,
        initialize: false,
        has_remote_text: false,
        has_remote_image: false,
        image_setup: image_offer.then_some(ImageSetup::Waiting),
        receiving: None,
        offer: None,
        accepting: None,
        reply: None,
    }));
    if images || image_offer {
        connector.attach_static_channel(image_channel::Channel::new(client, image_offer));
    } else {
        connector.attach_static_channel(client);
    }
}

pub(super) fn image_channel_id(channels: &StaticChannelSet) -> Option<u16> {
    channels.get_channel_id_by_type::<image_channel::Channel>()
}

pub(super) fn inspect_image_chunk(
    stage: &mut ActiveStage,
    bytes: &[u8],
) -> Result<Option<image_channel::ProgressSample>> {
    stage
        .get_svc_processor_mut::<image_channel::Channel>()
        .ok_or(Failed)?
        .inspect(bytes)
}

struct Offer {
    payload: Payload,
    expires: Instant,
}

enum Payload {
    Text(Zeroizing<String>),
    Image(Zeroizing<Vec<u8>>),
}

impl Payload {
    fn format(&self) -> ClipboardFormatId {
        match self {
            Self::Text(_) => TEXT,
            Self::Image(_) => DIB,
        }
    }
}

enum Reply {
    Pdu(OwnedFormatDataResponse),
    Image(Zeroizing<Vec<u8>>),
}

#[derive(Clone, Copy, Eq, PartialEq)]
enum ImageSetup {
    Waiting,
    AwaitEmptyAck,
    Ready,
    Retired,
}

enum ReceiptState {
    Active(Receipt),
    Image(ImageReceipt),
    // FormatDataResponse has no request ID. A late response must be drained
    // before another receive can be authorized for a different clipboard.
    Drain,
}

struct Backend {
    mailbox: Arc<Clipboard>,
    initialize: bool,
    has_remote_text: bool,
    has_remote_image: bool,
    image_setup: Option<ImageSetup>,
    receiving: Option<ReceiptState>,
    offer: Option<Offer>,
    accepting: Option<oneshot::Sender<bool>>,
    reply: Option<Reply>,
}

ironrdp::core::impl_as_any!(Backend);
impl fmt::Debug for Backend {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("ForegroundClipboard")
    }
}

// Require one final NUL and strict UTF-16. Reject a hidden suffix, malformed
// surrogate, or control anywhere rather than silently changing a preview.
fn decode(pdu: FormatDataResponse<'_>) -> Option<Zeroizing<Vec<u8>>> {
    if pdu.is_error() {
        return None;
    }
    let raw = pdu.data().strip_suffix(&[0, 0])?;
    let (units, tail) = raw.as_chunks::<2>();
    if !tail.is_empty() || units.is_empty() || units.len() > MAX_CHARS * 2 {
        return None;
    }
    let mut bytes = Zeroizing::new(Vec::with_capacity(MAX_CHARS.min(units.len()) * 4));
    for (i, c) in char::decode_utf16(units.iter().copied().map(u16::from_le_bytes)).enumerate() {
        let c = c.ok()?;
        if i >= MAX_CHARS || crate::tasks::hidden(c) {
            return None;
        }
        bytes.extend_from_slice(c.encode_utf8(&mut [0; 4]).as_bytes());
    }
    Some(bytes)
}

impl CliprdrBackend for Backend {
    fn temporary_directory(&self) -> &str {
        ""
    }
    fn client_capabilities(&self) -> Flags {
        Flags::empty()
    }
    fn on_process_negotiated_capabilities(&mut self, _: Flags) {}
    fn on_ready(&mut self) {
        if self.image_setup.is_none() {
            self.mailbox.set_ready(true);
        }
    }
    fn on_request_format_list(&mut self) {
        self.on_remote_copy(&[]);
        if let Some(setup) = &mut self.image_setup
            && (*setup != ImageSetup::Waiting || self.initialize)
        {
            *setup = ImageSetup::Retired;
            self.mailbox.set_ready(false);
            return;
        }
        self.initialize = true;
    }

    fn on_remote_copy(&mut self, formats: &[ClipboardFormat]) {
        // Receipt ownership changes when a new format list arrives, even if
        // the remote still advertises exactly the same formats.
        match self.mailbox.take_if(|_| true) {
            Some(Transfer::Receive(tx)) => {
                let _ = tx.send(None);
            }
            Some(Transfer::Offer(_, tx) | Transfer::OfferImage(_, tx)) => {
                let _ = tx.send(false);
            }
            Some(Transfer::PreviewImage(tx)) => tx.send(None),
            None => {}
        }
        self.offer = None;
        if self.image_setup.is_some()
            && let Some(tx) = self.accepting.take()
        {
            let _ = tx.send(false);
        }
        self.has_remote_text = advertised(formats, TEXT);
        self.has_remote_image = self.mailbox.images && advertised(formats, DIB);
        match self.receiving.take() {
            Some(ReceiptState::Active(tx)) => {
                self.receiving = Some(ReceiptState::Drain);
                let _ = tx.send(None);
            }
            Some(ReceiptState::Image(tx)) => {
                self.receiving = Some(ReceiptState::Drain);
                tx.send(None);
            }
            other => self.receiving = other,
        }
    }

    fn on_format_list_response(&mut self, ok: bool) {
        if let Some(setup) = &mut self.image_setup
            && *setup != ImageSetup::Ready
        {
            // An ACK for the initial empty format list can only initialize
            // the channel, never authorize a data response.
            *setup = if ok && *setup == ImageSetup::AwaitEmptyAck {
                ImageSetup::Ready
            } else {
                ImageSetup::Retired
            };
            self.mailbox.set_ready(*setup == ImageSetup::Ready);
            return;
        }
        if let Some(tx) = self.accepting.take() {
            let accepted = ok
                && self.offer.as_ref().is_some_and(|offer| {
                    self.image_setup.is_none()
                        || self.mailbox.image_offer_verified() && offer.expires > Instant::now()
                });
            if tx.send(accepted).is_err() || !accepted {
                self.offer = None;
            }
        }
    }

    fn on_format_data_request(&mut self, request: FormatDataRequest) {
        let approved = self
            .offer
            .take_if(|offer| request.format == offer.payload.format() && self.accepting.is_none())
            .filter(|offer| offer.expires > Instant::now());
        self.reply = Some(match approved.map(|offer| offer.payload) {
            Some(Payload::Text(text)) => {
                Reply::Pdu(OwnedFormatDataResponse::new_unicode_string(&text))
            }
            Some(Payload::Image(dib)) if self.mailbox.image_offer_verified() => Reply::Image(dib),
            _ => Reply::Pdu(OwnedFormatDataResponse::new_error()),
        });
    }

    fn on_format_data_response(&mut self, response: FormatDataResponse<'_>) {
        match self.receiving.take() {
            Some(ReceiptState::Active(tx)) if !tx.is_closed() => {
                let _ = tx.send(decode(response));
            }
            Some(ReceiptState::Image(tx)) if !tx.reply.is_closed() => {
                tx.send(
                    (!response.is_error())
                        .then(|| image::decode(response.data()))
                        .flatten(),
                );
            }
            _ => {}
        }
    }

    // No file capability is advertised, no file callbacks perform any I/O.
    fn on_file_contents_request(&mut self, _: FileContentsRequest) {}
    fn on_file_contents_response(&mut self, _: FileContentsResponse<'_>) {}
    fn on_lock(&mut self, _: LockDataId) {}
    fn on_unlock(&mut self, _: LockDataId) {}
}

fn advertised(formats: &[ClipboardFormat], format: ClipboardFormatId) -> bool {
    let mut matches = formats.iter().filter(|f| f.id == format);
    matches.next().is_some_and(|f| f.name.is_none()) && matches.next().is_none()
}

pub(super) struct ClipboardWrite {
    pub(super) wire: Zeroizing<Vec<u8>>,
    pub(super) image_response_bytes: Option<u32>,
}

pub(super) fn next(stage: &mut ActiveStage) -> Result<Option<ClipboardWrite>> {
    // The legacy text processor is unchanged when images were not approved.
    let images = stage
        .get_svc_processor::<image_channel::Channel>()
        .is_some();
    let channel = if images {
        &mut stage
            .get_svc_processor_mut::<image_channel::Channel>()
            .ok_or(Failed)?
            .client
    } else if let Some(client) = stage.get_svc_processor_mut::<CliprdrClient>() {
        client
    } else {
        return Ok(None);
    };
    let ready = channel.is_ready();
    let state = channel.downcast_backend_mut::<Backend>().ok_or(Failed)?;
    let image_verified = state.mailbox.image_offer_verified();
    state.offer.take_if(|v| {
        v.expires <= Instant::now() || matches!(v.payload, Payload::Image(_)) && !image_verified
    });
    if state.image_setup.is_some()
        && !image_verified
        && let Some(tx) = state.accepting.take()
    {
        let _ = tx.send(false);
    }
    let mut image_response_bytes = None;
    let messages = if std::mem::take(&mut state.initialize) {
        // The required initial advertisement contains zero local formats.
        if let Some(setup) = &mut state.image_setup {
            if *setup != ImageSetup::Waiting {
                return Ok(None);
            }
            *setup = ImageSetup::AwaitEmptyAck;
        }
        channel.initiate_copy(&[])
    } else if !ready {
        return Ok(None);
    } else if let Some(reply) = state.reply.take() {
        match reply {
            Reply::Pdu(pdu) => channel.submit_format_data(pdu),
            Reply::Image(dib) if image_verified => {
                image_response_bytes = Some(u32::try_from(dib.len()).map_err(|_| Failed)?);
                Ok(vec![offer::response(dib)].into())
            }
            Reply::Image(_) => channel.submit_format_data(OwnedFormatDataResponse::new_error()),
        }
    } else {
        match state.mailbox.take_if(|_| true) {
            Some(Transfer::Offer(text, tx)) => {
                if tx.is_closed()
                    || state.offer.is_some()
                    || state.accepting.is_some()
                    || state.receiving.is_some()
                {
                    let _ = tx.send(false);
                    return Ok(None);
                }
                state.has_remote_text = false;
                state.has_remote_image = false;
                state.offer = Some(Offer {
                    payload: Payload::Text(text),
                    expires: Instant::now() + OFFER_LIFETIME,
                });
                state.accepting = Some(tx);
                channel.initiate_copy(&[ClipboardFormat::new(TEXT)])
            }
            Some(Transfer::OfferImage(dib, tx)) => {
                if tx.is_closed()
                    || !image_verified
                    || state.image_setup != Some(ImageSetup::Ready)
                    || state.offer.is_some()
                    || state.accepting.is_some()
                    || state.receiving.is_some()
                {
                    let _ = tx.send(false);
                    return Ok(None);
                }
                state.offer = Some(Offer {
                    payload: Payload::Image(dib),
                    expires: Instant::now() + OFFER_LIFETIME,
                });
                state.accepting = Some(tx);
                channel.initiate_copy(&[ClipboardFormat::new(DIB)])
            }
            Some(Transfer::Receive(tx)) => {
                if tx.is_closed() || !state.has_remote_text || state.receiving.is_some() {
                    let _ = tx.send(None);
                    return Ok(None);
                }
                state.receiving = Some(ReceiptState::Active(tx));
                channel.initiate_paste(TEXT)
            }
            Some(Transfer::PreviewImage(tx)) => {
                if tx.reply.is_closed() || !state.has_remote_image || state.receiving.is_some() {
                    tx.send(None);
                    return Ok(None);
                }
                state.receiving = Some(ReceiptState::Image(tx));
                channel.initiate_paste(DIB)
            }
            None => return Ok(None),
        }
    }
    .map_err(|_| Failed)?;
    let bytes = if images {
        let messages: Vec<_> = messages.into();
        stage.process_svc_processor_messages::<image_channel::Channel>(messages.into())
    } else {
        stage.process_svc_processor_messages(messages)
    }
    .map_err(|_| Failed)?;
    Ok(Some(ClipboardWrite {
        wire: Zeroizing::new(bytes),
        image_response_bytes,
    }))
}
