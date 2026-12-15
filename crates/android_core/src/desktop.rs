//! User-selected, password-authenticated VNC inside an existing pinned SSH
//! session. No arbitrary destination, local listener or unencrypted socket.
mod actor;
mod protocol;
#[cfg(test)]
mod tests;

use crate::{
    RUNTIME,
    channel::LiveChannel,
    ssh::{
        RemoteError::{self, Failed, Offline, Permission, Trust},
        Session, scoped,
    },
};
use actor::{Input, Reply};
use protocol::{Size, VncRect};
use std::{sync::Arc, time::Duration};
use tokio::{
    io::{AsyncRead, AsyncWrite},
    sync::{mpsc, oneshot, watch},
    time::timeout,
};
use zeroize::Zeroizing;

type Result<T> = std::result::Result<T, RemoteError>;
type Live = Arc<dyn Fn() -> bool + Send + Sync>;

#[derive(uniffi::Object)]
pub struct VncViewer {
    size: Size,
    interactive: bool,
    live: Live,
    stop: watch::Sender<bool>,
    frames: mpsc::Sender<Reply<Vec<VncRect>>>,
    events: mpsc::Sender<Input>,
}

fn permitted(port: u16, password: &[u8]) -> bool {
    (5900..=5999).contains(&port)
        && (1..=8).contains(&password.len())
        && password.iter().all(|b| (32..=126).contains(b))
}

#[uniffi::export]
impl Session {
    pub async fn open_vnc(
        self: Arc<Self>,
        port: u16,
        password: Vec<u8>,
        interactive: bool,
    ) -> Result<Arc<VncViewer>> {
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
                let owner = self.clone();
                let lease = self.clone();
                start(
                    channel.into_stream(),
                    password,
                    interactive,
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
    live: Live,
    retired: impl Future<Output = ()> + Send + 'static,
) -> Result<Arc<VncViewer>> {
    let (stop, mut shutdown) = watch::channel(false);
    let owner = live.clone();
    let stopped = stop.subscribe();
    let mut guarded = LiveChannel(stream, move || !*stopped.borrow() && owner());
    let size = protocol::handshake(&mut guarded, password).await?;
    if !live() {
        return Err(Offline);
    }
    let (frames, frame_rx) = mpsc::channel(1);
    let (events, event_rx) = mpsc::channel(4);
    RUNTIME.spawn(async move {
        tokio::select! {
            biased;
            _ = shutdown.changed() => {}
            _ = retired => {}
            _ = actor::serve(guarded, size, frame_rx, event_rx) => {}
        }
    });
    Ok(Arc::new(VncViewer {
        size,
        interactive,
        live,
        stop,
        frames,
        events,
    }))
}

// Dropping a Kotlin call can abandon a partially consumed RFB message.
// Revoke the viewer immediately; don't wait for the I/O task to notice EOF.
struct Pending<'a>(Option<&'a VncViewer>);
impl Drop for Pending<'_> {
    fn drop(&mut self) {
        if let Some(viewer) = self.0 {
            viewer.disconnect();
        }
    }
}

impl VncViewer {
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
impl VncViewer {
    pub fn width(&self) -> u16 {
        self.size.0
    }
    pub fn height(&self) -> u16 {
        self.size.1
    }
    pub fn connected(&self) -> bool {
        !*self.stop.borrow() && !self.frames.is_closed() && (self.live)()
    }
    pub fn disconnect(&self) {
        self.stop.send_replace(true);
    }
    pub async fn next_frame(self: Arc<Self>) -> Result<Vec<VncRect>> {
        self.exchange(&self.frames, |reply| reply).await
    }

    // Emit only paired events. No held modifiers, hooks, clipboard or recording.
    pub async fn click(self: Arc<Self>, x: u16, y: u16, button: u8) -> Result<()> {
        if !self.interactive {
            return Err(Permission);
        }
        if x >= self.width() || y >= self.height() || !matches!(button, 1 | 3 | 4 | 5) {
            return Err(Failed);
        }
        let [a, b] = x.to_be_bytes();
        let [c, d] = y.to_be_bytes();
        let packet = vec![5, 1 << (button - 1), a, b, c, d, 5, 0, a, b, c, d];
        self.exchange(&self.events, |reply| (packet, reply)).await
    }

    pub async fn press(self: Arc<Self>, keysym: u32) -> Result<()> {
        if !self.interactive {
            return Err(Permission);
        }
        if !matches!(keysym, 32..=126 | 0xff08 | 0xff09 | 0xff0d | 0xff1b | 0xff51..=0xff54 | 0xffff)
        {
            return Err(Failed);
        }
        let [a, b, c, d] = keysym.to_be_bytes();
        let packet = vec![4, 1, 0, 0, a, b, c, d, 4, 0, 0, 0, a, b, c, d];
        self.exchange(&self.events, |reply| (packet, reply)).await
    }
}
