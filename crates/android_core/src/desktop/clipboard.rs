//! Explicit single-use requests only. There is no OS clipboard handle here.
//! Only the live display actor may move a request to the wire.
use super::{
    Controls, DesktopViewer, Failed, Input, Mutex, Offline, Pending, Permission, Result, scoped,
};
use std::{
    sync::{
        Arc, Mutex as Slot,
        atomic::{AtomicBool, AtomicU32, Ordering},
    },
    time::Duration,
};
use tokio::{
    sync::{oneshot, watch},
    time::timeout,
};
use zeroize::Zeroizing;

pub(crate) const MAX_CHARS: usize = 4096;
pub(crate) type Receipt = oneshot::Sender<Option<Zeroizing<Vec<u8>>>>;
pub(crate) type ImageProgress = watch::Sender<(u32, u32)>;

pub(crate) struct ImageReceipt {
    pub(crate) reply: oneshot::Sender<Option<IncomingImage>>,
    pub(crate) progress: Option<Arc<ImageProgress>>,
}

impl ImageReceipt {
    pub(crate) fn send(self, value: Option<IncomingImage>) {
        // Revoke undelivered progress before making the terminal result ready.
        drop(self.progress);
        let _ = self.reply.send(value);
    }
}

pub(crate) struct IncomingImage {
    pub width: u16,
    pub height: u16,
    pub pixels: Zeroizing<Vec<u8>>,
}

#[derive(uniffi::Record)]
pub struct ClipboardImage {
    pub width: u16,
    pub height: u16,
    pub bgra: Vec<u8>,
}

/// While one approved RDP image preview is in flight. No terminal or decode signal.
#[uniffi::export(callback_interface)]
pub trait ClipboardImageProgress: Send + Sync {
    fn on_bytes(&self, received: u32, total: u32);
}

pub(crate) enum Transfer {
    Offer(Zeroizing<String>, oneshot::Sender<bool>),
    Receive(Receipt),
    PreviewImage(ImageReceipt),
    OfferImage(Zeroizing<Vec<u8>>, oneshot::Sender<bool>),
}

pub(crate) struct Clipboard {
    ready: AtomicBool,
    text: bool,
    pub(crate) images: bool,
    offer: Option<OfferAdmission>,
    flight: Mutex<()>,
    request: Slot<Option<Transfer>>,
}

#[derive(Default)]
struct OfferAdmission {
    verified: AtomicBool,
    used: AtomicBool,
    image_response_written_bytes: AtomicU32,
}

#[derive(Clone, Copy)]
enum Action {
    Text,
    Preview,
    OfferImage,
}

impl Clipboard {
    pub(crate) fn new(ready: bool) -> Arc<Self> {
        Self::with_permissions(ready, true, false, false)
    }

    pub(crate) fn rdp(text: bool, images: bool) -> Arc<Self> {
        Self::with_permissions(false, text, images, false)
    }

    pub(crate) fn rdp_image_offer() -> Arc<Self> {
        Self::with_permissions(false, false, false, true)
    }

    fn with_permissions(ready: bool, text: bool, images: bool, offer: bool) -> Arc<Self> {
        Arc::new(Self {
            ready: AtomicBool::new(ready),
            text,
            images,
            offer: offer.then(OfferAdmission::default),
            flight: Mutex::new(()),
            request: Slot::default(),
        })
    }

    pub(crate) fn image_offer_mode(&self) -> bool {
        self.offer.is_some()
    }

    pub(crate) fn image_offer_verified(&self) -> bool {
        self.offer
            .as_ref()
            .is_some_and(|permit| permit.verified.load(Ordering::Acquire))
    }

    pub(crate) fn set_image_offer_verified(&self, allowed: bool) {
        if let Some(permit) = &self.offer {
            permit.verified.store(allowed, Ordering::Release);
        }
    }

    pub(crate) fn record_image_response_write(&self, bytes: u32) {
        if let Some(offer) = &self.offer
            && offer.verified.load(Ordering::Acquire)
            && offer.used.load(Ordering::Acquire)
        {
            // Only the already-approved response can reach the writer, at most once.
            let _ = offer.image_response_written_bytes.compare_exchange(
                0,
                bytes,
                Ordering::Release,
                Ordering::Relaxed,
            );
        }
    }

    pub(crate) fn set_ready(&self, ready: bool) {
        self.ready.store(ready, Ordering::Release);
    }

    pub(crate) fn clear(&self) {
        self.set_ready(false);
        self.set_image_offer_verified(false);
        self.take_if(|_| true);
    }

    pub(crate) fn take_if(
        &self,
        predicate: impl FnOnce(&mut Transfer) -> bool,
    ) -> Option<Transfer> {
        self.request
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .take_if(predicate)
    }
}

pub(crate) fn line(text: &str, max: usize) -> bool {
    !text.is_empty() && text.chars().count() <= max && !text.contains(crate::tasks::hidden)
}

impl DesktopViewer {
    async fn transfer<T: Send + 'static>(
        &self,
        direction: Action,
        make: impl FnOnce(oneshot::Sender<T>) -> Transfer,
    ) -> Result<Option<T>> {
        let clipboard = self.clipboard.as_ref().ok_or(Permission)?;
        let _flight = clipboard.flight.try_lock().map_err(|_| Failed)?;
        if !self.clipboard_allowed(direction) {
            return Ok(None);
        }
        self.transfer_claimed(clipboard, make).await
    }

    // Callers keep the same mailbox flight mutex through admission and ack.
    async fn transfer_claimed<T: Send + 'static>(
        &self,
        clipboard: &Clipboard,
        make: impl FnOnce(oneshot::Sender<T>) -> Transfer,
    ) -> Result<Option<T>> {
        let mut revoke = Pending(Some(self));
        let (tx, rx) = oneshot::channel();
        let command = make(tx);
        // A text timeout is already a supported nonterminal outcome. An image
        // timeout retires the route; no partial large response survives rearming.
        let text_receive = matches!(command, Transfer::Receive(_));
        *clipboard.request.lock().map_err(|_| Failed)? = Some(command);
        let result = tokio::select! {
            biased;
            _ = self.frames.closed() => return Err(Offline),
            value = scoped(async move { timeout(Duration::from_secs(20), rx).await }) =>
                value.map_err(|_| Offline)?,
        };
        clipboard.take_if(|_| true);
        let answer = match result {
            Ok(Ok(value)) => Some(value),
            Err(_) if text_receive => None,
            _ => return Err(Offline), // Ambiguous write: retire, never retry.
        };
        if !self.connected() {
            return Err(Offline);
        }
        revoke.0 = None;
        Ok(answer)
    }

    fn clipboard_allowed(&self, direction: Action) -> bool {
        self.connected()
            && self.clipboard.as_ref().is_some_and(|c| {
                c.ready.load(Ordering::Acquire)
                    && match direction {
                        Action::Text => self.controls != Controls::ViewOnly && c.text,
                        Action::Preview => self.controls != Controls::ViewOnly && c.images,
                        Action::OfferImage => c.offer.as_ref().is_some_and(|permit| {
                            permit.verified.load(Ordering::Acquire)
                                && !permit.used.load(Ordering::Acquire)
                        }),
                    }
            })
    }
}

#[uniffi::export]
impl DesktopViewer {
    pub fn clipboard_available(&self) -> bool {
        self.clipboard_allowed(Action::Text)
    }

    /// Only the remote keyboard chord. This never reads or offers clipboard data.
    pub async fn paste_remote_clipboard(self: Arc<Self>) -> Result<()> {
        let clipboard = self.clipboard.as_ref().ok_or(Permission)?;
        let _flight = clipboard.flight.try_lock().map_err(|_| Failed)?;
        if !self.clipboard_available() {
            return Err(Permission);
        }
        self.send_input(Input::PasteClipboard).await
    }

    pub fn image_preview_available(&self) -> bool {
        self.clipboard_allowed(Action::Preview)
    }

    pub fn image_offer_available(&self) -> bool {
        self.clipboard_allowed(Action::OfferImage)
    }

    /// Exact DIB payload bytes written for the single reviewed RDP image offer.
    /// This is not a remote delivery or paste acknowledgement.
    pub fn clipboard_image_response_written_bytes(&self) -> Option<u32> {
        let clipboard = self.clipboard.as_ref()?;
        let offer = clipboard.offer.as_ref()?;
        if !self.connected()
            || !clipboard.ready.load(Ordering::Acquire)
            || !offer.verified.load(Ordering::Acquire)
        {
            return None;
        }
        let bytes = offer.image_response_written_bytes.load(Ordering::Acquire);
        (bytes > 0).then_some(bytes)
    }

    // Input is a reviewed opaque BGRA pixel snapshot, never an encoded document.
    // Success means the host accepted the format list, not that it read or pasted any pixels.
    pub async fn offer_clipboard_image(
        self: Arc<Self>,
        width: u16,
        height: u16,
        bgra: Vec<u8>,
    ) -> Result<bool> {
        let bgra = Zeroizing::new(bgra);
        let clipboard = self.clipboard.as_ref().ok_or(Permission)?;
        let _flight = clipboard.flight.try_lock().map_err(|_| Failed)?;
        if !self.image_offer_available() {
            return Ok(false);
        }
        let dib = scoped(async move { crate::rdp::encode_clipboard_dib(width, height, &bgra) })
            .await
            .map_err(|_| Offline)?;
        let Some(dib) = dib else { return Ok(false) };
        if !self.image_offer_available() {
            return Ok(false);
        }
        let permit = clipboard.offer.as_ref().ok_or(Permission)?;
        permit.used.store(true, Ordering::Release);
        Ok(self
            .transfer_claimed(clipboard, |tx| Transfer::OfferImage(dib, tx))
            .await?
            .unwrap_or(false))
    }

    #[uniffi::method(default(observer = None))]
    pub async fn receive_clipboard_image(
        self: Arc<Self>,
        observer: Option<Box<dyn ClipboardImageProgress>>,
    ) -> Result<Option<ClipboardImage>> {
        let (progress, updates) = observer.as_ref().map_or((None, None), |_| {
            let (tx, rx) = watch::channel((0, 0));
            (Some(Arc::new(tx)), Some(rx))
        });
        let fetch = self.transfer(Action::Preview, move |reply| {
            Transfer::PreviewImage(ImageReceipt { reply, progress })
        });
        let reply = if let (Some(observer), Some(mut updates)) = (observer, updates) {
            tokio::pin!(fetch);
            loop {
                tokio::select! {
                    biased;
                    result = &mut fetch => break result,
                    change = updates.changed() => {
                        if change.is_err() || updates.has_changed().is_err() || !self.image_preview_available() {
                            break fetch.await;
                        }
                        let (received, total) = *updates.borrow_and_update();
                        // Outside the display actor and without holding a watch lock.
                        observer.on_bytes(received, total);
                    }
                }
            }
        } else {
            fetch.await
        }?;
        Ok(reply.flatten().map(|mut image| ClipboardImage {
            width: image.width,
            height: image.height,
            bgra: std::mem::take(&mut *image.pixels),
        }))
    }

    pub async fn send_clipboard_text(self: Arc<Self>, text: Vec<u8>) -> Result<bool> {
        let bytes = Zeroizing::new(text);
        if !(1..=MAX_CHARS * 4).contains(&bytes.len()) {
            return Ok(false);
        }
        let Ok(text) = std::str::from_utf8(&bytes) else {
            return Ok(false);
        };
        if !line(text, MAX_CHARS) {
            return Ok(false);
        }
        let offer = Zeroizing::new(text.to_owned());
        drop(bytes);
        Ok(self
            .transfer(Action::Text, |tx| Transfer::Offer(offer, tx))
            .await?
            .unwrap_or(false))
    }

    pub async fn receive_clipboard_text(self: Arc<Self>) -> Result<Option<Vec<u8>>> {
        let reply = self.transfer(Action::Text, Transfer::Receive).await?;
        // Ownership passes to the one foreground caller, never a global cache.
        Ok(reply.flatten().map(|mut value| std::mem::take(&mut *value)))
    }
}
