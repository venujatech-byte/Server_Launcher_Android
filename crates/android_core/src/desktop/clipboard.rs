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

pub(crate) enum Transfer {
    Offer(Zeroizing<String>, oneshot::Sender<bool>),
    Receive(Receipt),
}

pub(crate) struct Clipboard {
    ready: AtomicBool,
    flight: Mutex<()>,
    request: Slot<Option<Transfer>>,
}

impl Clipboard {
    pub(crate) fn new(ready: bool) -> Arc<Self> {
        Arc::new(Self {
            ready: AtomicBool::new(ready),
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
        make: impl FnOnce(oneshot::Sender<T>) -> Transfer,
    ) -> Result<Option<T>> {
        let clipboard = self.clipboard.as_ref().ok_or(Permission)?;
        let _flight = clipboard.flight.try_lock().map_err(|_| Failed)?;
        if !self.clipboard_available() {
            return Ok(None);
        }

        let mut revoke = Pending(Some(self));
        let (tx, rx) = oneshot::channel();
        let command = make(tx);
        let receiving = matches!(command, Transfer::Receive(_));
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
            Err(_) if receiving => None,
            _ => return Err(Offline), // Ambiguous write: retire, never retry.
        };
        if !self.connected() {
            return Err(Offline);
        }
        revoke.0 = None;
        Ok(answer)
    }
}

#[uniffi::export]
impl DesktopViewer {
    pub fn clipboard_available(&self) -> bool {
        self.controls != Controls::ViewOnly
            && self.connected()
            && self
                .clipboard
                .as_ref()
                .is_some_and(|c| c.ready.load(Ordering::Acquire))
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
            .transfer(|tx| Transfer::Offer(offer, tx))
            .await?
            .unwrap_or(false))
    }

    pub async fn receive_clipboard_text(self: Arc<Self>) -> Result<Option<Vec<u8>>> {
        let reply = self.transfer(Transfer::Receive).await?;
        // Ownership passes to the one foreground caller, never a global cache.
        Ok(reply.flatten().map(|mut value| std::mem::take(&mut *value)))
    }
}
