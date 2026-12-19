//! User-selected, authenticated desktops inside an existing pinned SSH
//! session. No arbitrary destination, local listener or unencrypted socket.
mod actor;
pub(crate) mod audio;
use audio::Playback;
pub(crate) mod clipboard;
mod cut_text;
pub(crate) use actor::deliver;
use clipboard::Clipboard;
mod protocol;
mod service;
#[cfg(test)]
mod tests;
mod vnc_start;
mod vnc_units;
mod xfce;
mod xrdp_control;
mod xrdp_journal;
mod xrdp_xorg;

use crate::{
    RUNTIME,
    channel::LiveChannel,
    ssh::{
        RemoteError::{self, Failed, Offline, Permission, Trust},
        Session, scoped,
    },
};

use std::{sync::Arc, time::Duration};
use tokio::{
    io::{AsyncRead, AsyncWrite},
    sync::{Mutex, mpsc, oneshot, watch},
    time::timeout,
};
use zeroize::Zeroizing;

type Result<T> = std::result::Result<T, RemoteError>;
pub(crate) const MAX_PIXELS: usize = 2_359_296;
#[derive(uniffi::Record)]
pub struct DesktopRect {
    pub x: u16,
    pub y: u16,
    pub width: u16,
    pub height: u16,
    pub bgra: Vec<u8>,
    /// VNC CopyRect source in the current framebuffer; BGRA is empty for copies.
    #[uniffi(default = None)]
    pub copy_from: Option<DesktopPoint>,
}

#[derive(uniffi::Record)]
pub struct DesktopPoint {
    pub x: u16,
    pub y: u16,
}

#[derive(Clone, Copy)]
pub(crate) struct Size(pub u16, pub u16);

impl Size {
    pub(crate) fn checked(width: u16, height: u16) -> Result<Self> {
        if !(1..=4096).contains(&width)
            || !(1..=4096).contains(&height)
            || usize::from(width) * usize::from(height) > MAX_PIXELS
        {
            return Err(Failed);
        }
        Ok(Self(width, height))
    }
}

pub(crate) type Live = Arc<dyn Fn() -> bool + Send + Sync>;
pub(crate) type Reply<T> = oneshot::Sender<Result<T>>;
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Controls {
    ViewOnly,
    Keys,
    Text,
}

pub(crate) enum Input {
    Click { x: u16, y: u16, button: u8 },
    MovePointer { x: u16, y: u16 },
    Press(u32),
    SwitchWindows,
    TerminalShortcut,
    PasteClipboard,
    Text(Zeroizing<Vec<char>>),
}
pub(crate) type Event = (Input, Reply<()>);
pub(crate) struct Requests {
    pub frames: mpsc::Receiver<Reply<Vec<DesktopRect>>>,
    pub events: mpsc::Receiver<Event>,
    pub clipboard: Option<Arc<Clipboard>>,
}
pub(crate) struct Route {
    live: Live,
    stop: watch::Sender<bool>,
}

#[derive(uniffi::Object)]
pub struct DesktopViewer {
    size: Size,
    controls: Controls,
    route: Route,
    frames: mpsc::Sender<Reply<Vec<DesktopRect>>>,
    events: Mutex<mpsc::Sender<Event>>,
    clipboard: Option<Arc<Clipboard>>,
    audio: Option<Arc<Playback>>,
}

fn permitted(port: u16, password: &[u8]) -> bool {
    (5900..=5999).contains(&port)
        && (1..=8).contains(&password.len())
        && password.iter().all(|b| (32..=126).contains(b))
}

#[uniffi::export]
impl Session {
    pub async fn test_vnc_transport(self: Arc<Self>, port: u16) -> Result<()> {
        if !(5900..=5999).contains(&port) {
            return Err(Failed);
        }
        if !self.connected() {
            return Err(Offline);
        }
        scoped(async move {
            let open = async {
                let channel = self
                    .handle
                    .channel_open_direct_tcpip("127.0.0.1", port.into(), "127.0.0.1", 0)
                    .await
                    .map_err(|_| Offline)?;
                let lease = Route::new(Arc::new({
                    let owner = self.clone();
                    move || owner.connected()
                }));
                protocol::verify_offer(&mut lease.guard(channel.into_stream())).await
            };
            tokio::select! {
                biased;
                _ = self.until_retired() => Err(Offline),
                result = timeout(Duration::from_secs(8), open) => result.unwrap_or(Err(Offline)),
            }
        })
        .await
        .map_err(|_| Offline)?
    }

    /// Test the selected VNC password without opening a viewer or joining
    /// its framebuffer session. Never requests an anonymous method.
    pub async fn test_vnc_login(self: Arc<Self>, port: u16, password: Vec<u8>) -> Result<()> {
        let password = Zeroizing::new(password);
        if !permitted(port, &password) {
            return Err(Failed);
        }
        if !self.connected() {
            return Err(Offline);
        }
        scoped(async move {
            let open = async {
                let channel = self
                    .handle
                    .channel_open_direct_tcpip("127.0.0.1", port.into(), "127.0.0.1", 0)
                    .await
                    .map_err(|_| Offline)?;
                let lease = Route::new(Arc::new({
                    let owner = self.clone();
                    move || owner.connected()
                }));
                protocol::verify_login(&mut lease.guard(channel.into_stream()), password).await
            };
            tokio::select! {
                biased;
                _ = self.until_retired() => Err(Offline),
                result = timeout(Duration::from_secs(8), open) => result.unwrap_or(Err(Offline)),
            }
        })
        .await
        .map_err(|_| Offline)?
    }

    pub async fn open_vnc(
        self: Arc<Self>,
        port: u16,
        password: Vec<u8>,
        interactive: bool,
        clipboard: bool,
    ) -> Result<Arc<DesktopViewer>> {
        let password = Zeroizing::new(password);
        if clipboard && !interactive {
            return Err(Permission);
        }
        if !permitted(port, &password) {
            return Err(Failed);
        }
        if !self.connected() {
            return Err(Offline);
        }
        scoped(async move {
            let open = async {
                let channel = self
                    .handle
                    .channel_open_direct_tcpip("127.0.0.1", port.into(), "127.0.0.1", 0)
                    .await
                    .map_err(|_| Offline)?;
                let owner = self.clone();
                let lease = self.clone();
                start(
                    channel.into_stream(),
                    password,
                    interactive,
                    clipboard,
                    Arc::new(move || owner.connected()),
                    async move { lease.until_retired().await },
                )
                .await
            };
            tokio::select! {
                biased;
                _ = self.until_retired() => Err(Offline),
                result = timeout(Duration::from_secs(15), open) => result.unwrap_or(Err(Offline)),
            }
        })
        .await
        .map_err(|_| Offline)?
    }
}

async fn start(
    stream: impl AsyncRead + AsyncWrite + Unpin + Send + 'static,
    password: Zeroizing<Vec<u8>>,
    interactive: bool,
    clipboard: bool,
    live: Live,
    retired: impl Future<Output = ()> + Send + 'static,
) -> Result<Arc<DesktopViewer>> {
    let route = Route::new(live);
    let mut guarded = route.guard(stream);
    let size = protocol::handshake(&mut guarded, password).await?;
    let controls = if interactive {
        Controls::Text
    } else {
        Controls::ViewOnly
    };
    let clipboard = clipboard.then(|| Clipboard::new(true));
    route.run(size, controls, clipboard, None, retired, move |requests| {
        actor::serve(guarded, size, requests)
    })
}

impl Route {
    pub(crate) fn new(live: Live) -> Self {
        Self {
            live,
            stop: watch::channel(false).0,
        }
    }
    pub(crate) fn guard<T>(&self, stream: T) -> LiveChannel<T, impl Fn() -> bool + use<T>> {
        let live = self.live.clone();
        let stopped = self.stop.subscribe();
        LiveChannel(stream, move || !*stopped.borrow() && live())
    }

    pub(crate) fn run<F>(
        self,
        size: Size,
        controls: Controls,
        clipboard: Option<Arc<Clipboard>>,
        audio: Option<Arc<Playback>>,
        retired: impl Future<Output = ()> + Send + 'static,
        serve: impl FnOnce(Requests) -> F + Send + 'static,
    ) -> Result<Arc<DesktopViewer>>
    where
        F: Future<Output = ()> + Send + 'static,
    {
        if !(self.live)() {
            return Err(Offline);
        }
        if controls == Controls::ViewOnly
            && clipboard.as_ref().is_some_and(|c| !c.image_offer_mode())
        {
            return Err(Permission);
        }
        let mut shutdown = self.stop.subscribe();
        let mailbox = clipboard.clone();
        let playback = audio.clone();
        let (frames, frame_rx) = mpsc::channel(1);
        let (events, event_rx) = mpsc::channel(1);
        RUNTIME.spawn(async move {
            let requests = Requests {
                frames: frame_rx,
                events: event_rx,
                clipboard: mailbox.clone(),
            };
            tokio::select! {
                biased;
                _ = shutdown.changed() => {}
                _ = retired => {}
                _ = serve(requests) => {}
            }
            if let Some(playback) = playback {
                playback.stop();
            }
            if let Some(clip) = mailbox {
                clip.clear();
            }
        });
        Ok(Arc::new(DesktopViewer {
            size,
            controls,
            route: self,
            frames,
            events: Mutex::new(events),
            clipboard,
            audio,
        }))
    }
}

// Dropping a Kotlin call can abandon a partially consumed RFB message.
// Revoke the viewer immediately; don't wait for the I/O task to notice EOF.
struct Pending<'a>(Option<&'a DesktopViewer>);
impl Drop for Pending<'_> {
    fn drop(&mut self) {
        if let Some(viewer) = self.0 {
            viewer.disconnect();
        }
    }
}

impl DesktopViewer {
    // Do not enqueue a second input behind an unconfirmed write. A dropped
    // exchange retires the viewer rather than replaying a partial line.
    async fn send_input(&self, event: Input) -> Result<()> {
        if self.controls == Controls::ViewOnly
            || (matches!(event, Input::Text(_) | Input::Press(32..=126))
                && self.controls != Controls::Text)
        {
            return Err(Permission);
        }
        let events = self.events.try_lock().map_err(|_| Failed)?;
        self.exchange(&events, |reply| (event, reply)).await
    }

    async fn exchange<T, C>(
        &self,
        sender: &mpsc::Sender<C>,
        build: impl FnOnce(Reply<T>) -> C,
    ) -> Result<T> {
        if !self.connected() {
            return Err(Offline);
        }
        let (reply, result) = oneshot::channel();
        sender.try_send(build(reply)).map_err(|_| Failed)?;
        let mut pending = Pending(Some(self));
        let value = result.await.map_err(|_| Offline)??;
        pending.0 = None;
        if !self.connected() {
            return Err(Offline);
        }
        Ok(value)
    }
}

#[uniffi::export]
impl DesktopViewer {
    pub fn width(&self) -> u16 {
        self.size.0
    }
    pub fn height(&self) -> u16 {
        self.size.1
    }
    pub fn connected(&self) -> bool {
        !*self.route.stop.borrow() && !self.frames.is_closed() && (self.route.live)()
    }
    pub fn typing_available(&self) -> bool {
        self.controls == Controls::Text && self.connected()
    }
    pub fn disconnect(&self) {
        self.route.stop.send_replace(true);
        self.stop_audio();
        if let Some(clip) = &self.clipboard {
            clip.clear();
        }
    }
    pub async fn next_frame(self: Arc<Self>) -> Result<Vec<DesktopRect>> {
        self.exchange(&self.frames, |reply| reply).await
    }

    // Emit only paired events. No latched modifiers, key hooks or recording.
    pub async fn click(self: Arc<Self>, x: u16, y: u16, button: u8) -> Result<()> {
        if x >= self.width() || y >= self.height() || !matches!(button, 1 | 3 | 4 | 5) {
            return Err(Failed);
        }
        self.send_input(Input::Click { x, y, button }).await
    }

    /// Move only: no buttons, wheel, keyboard event, or fallbacks.
    pub async fn move_pointer(self: Arc<Self>, x: u16, y: u16) -> Result<()> {
        if x >= self.width() || y >= self.height() {
            return Err(Failed);
        }
        self.send_input(Input::MovePointer { x, y }).await
    }

    pub async fn press(self: Arc<Self>, keysym: u32) -> Result<()> {
        if !matches!(keysym, 32..=126 | 0xff08 | 0xff09 | 0xff0d | 0xff1b | 0xff51..=0xff54 | 0xffff)
        {
            return Err(Failed);
        }
        self.send_input(Input::Press(keysym)).await
    }

    /// One fixed chord, available with keyboard control even without text typing.
    pub async fn switch_windows(self: Arc<Self>) -> Result<()> {
        self.send_input(Input::SwitchWindows).await
    }

    /// Send only Ctrl+Alt+T. The remote desktop decides whether it opens a terminal.
    pub async fn send_terminal_shortcut(self: Arc<Self>) -> Result<()> {
        self.send_input(Input::TerminalShortcut).await
    }

    // Explicit one-shot text, never a paste or a submit. Validate every
    // scalar before making any part of the line available to the writer.
    pub async fn type_text(self: Arc<Self>, text: Vec<u8>) -> Result<()> {
        let text = Zeroizing::new(text);
        if !(1..=512).contains(&text.len()) {
            return Err(Failed);
        }
        let line = std::str::from_utf8(&text).map_err(|_| Failed)?;
        if !clipboard::line(line, 128) {
            return Err(Failed);
        }
        let chars = Zeroizing::new(line.chars().collect());
        drop(text);
        self.send_input(Input::Text(chars)).await
    }
}
