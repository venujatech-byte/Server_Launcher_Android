//! Explicit single-use requests only. There is no OS clipboard handle here.
//! Only the live display actor may move a request to the wire.
use super::{Controls, DesktopViewer, Failed, Mutex, Offline, Pending, Permission, Result, scoped};
use std::{
    sync::{
        Arc, Mutex as Slot,
        atomic::{AtomicBool, Ordering},
    },
    time::Duration,
};
use tokio::{sync::oneshot, time::timeout};
use zeroize::Zeroizing;

pub(crate) const MAX_CHARS: usize = 4096;
pub(crate) type Receipt = oneshot::Sender<Option<Zeroizing<Vec<u8>>>>;
pub(crate) type ImageReceipt = oneshot::Sender<Option<IncomingImage>>;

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

pub(crate) enum Transfer {
    Offer(Zeroizing<String>, oneshot::Sender<bool>),
    Receive(Receipt),
    PreviewImage(ImageReceipt),
}

pub(crate) struct Clipboard {
    ready: AtomicBool,
    text: bool,
    pub(crate) images: bool,
    flight: Mutex<()>,
    request: Slot<Option<Transfer>>,
}

impl Clipboard {
    pub(crate) fn new(ready: bool) -> Arc<Self> {
        Self::with_permissions(ready, true, false)
    }

    pub(crate) fn rdp(text: bool, images: bool) -> Arc<Self> {
        Self::with_permissions(false, text, images)
    }

    fn with_permissions(ready: bool, text: bool, images: bool) -> Arc<Self> {
        Arc::new(Self {
            ready: AtomicBool::new(ready),
            text,
            images,
            flight: Mutex::new(()),
            request: Slot::default(),
        })
    }

    pub(crate) fn set_ready(&self, ready: bool) {
        self.ready.store(ready, Ordering::Release);
    }

    pub(crate) fn clear(&self) {
        self.set_ready(false);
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
        image: bool,
        make: impl FnOnce(oneshot::Sender<T>) -> Transfer,
    ) -> Result<Option<T>> {
        let clipboard = self.clipboard.as_ref().ok_or(Permission)?;
        let _flight = clipboard.flight.try_lock().map_err(|_| Failed)?;
        if !self.clipboard_allowed(image) {
            return Ok(None);
        }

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

    fn clipboard_allowed(&self, image: bool) -> bool {
        self.controls != Controls::ViewOnly
            && self.connected()
            && self.clipboard.as_ref().is_some_and(|c| {
                (if image { c.images } else { c.text }) && c.ready.load(Ordering::Acquire)
            })
    }
}

#[uniffi::export]
impl DesktopViewer {
    pub fn clipboard_available(&self) -> bool {
        self.clipboard_allowed(false)
    }

    pub fn image_preview_available(&self) -> bool {
        self.clipboard_allowed(true)
    }

    pub async fn receive_clipboard_image(self: Arc<Self>) -> Result<Option<ClipboardImage>> {
        let reply = self.transfer(true, Transfer::PreviewImage).await?;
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
            .transfer(false, |tx| Transfer::Offer(offer, tx))
            .await?
            .unwrap_or(false))
    }

    pub async fn receive_clipboard_text(self: Arc<Self>) -> Result<Option<Vec<u8>>> {
        let reply = self.transfer(false, Transfer::Receive).await?;
        // Ownership passes to the one foreground caller, never a global cache.
        Ok(reply.flatten().map(|mut value| std::mem::take(&mut *value)))
    }
}
