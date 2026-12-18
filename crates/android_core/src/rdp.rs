//! RDP on the verified SSH owner's remote loopback. The caller
//! supplies a separately verified SHA-256 certificate pin for every login.
mod audio;
mod bitmap;
mod bounds;
mod certificate;
mod clipboard;
mod drive;
mod handshake;
mod input;
mod options;
mod screen;
#[cfg(test)]
mod tests;

use crate::{
    desktop::{Controls, DesktopViewer, Route, Size, audio::Playback, clipboard::Clipboard},
    ssh::{
        RemoteError::{self, Failed, Offline, Permission, Trust},
        Session, scoped,
    },
};
pub(crate) use clipboard::encode_clipboard_dib;
use ironrdp::pdu::{nego::SecurityProtocol, rdp::capability_sets::InputFlags};
use std::{sync::Arc, time::Duration};
use tokio::time::timeout;
use zeroize::Zeroizing;

type Result<T> = std::result::Result<T, RemoteError>;
const SVC_LIMIT: usize = 32 * 1024;
const LOOPBACK: &str = "127.0.0.1";

#[derive(Debug, Copy, Clone, Eq, PartialEq, uniffi::Enum)]
pub enum RdpSecurity {
    Nla,
    XrdpTls,
}

#[derive(Debug, Copy, Clone, Eq, PartialEq, uniffi::Enum)]
pub enum RdpImageMode {
    Off,
    Preview,
    Offer,
}

struct Login {
    security: RdpSecurity,
    clipboard: Option<Arc<Clipboard>>,
    audio: Option<Arc<Playback>>,
    shared_file: Option<Zeroizing<Vec<u8>>>,
    pin: [u8; 32],
    user: String,
    password: Zeroizing<Vec<u8>>,
    size: Size,
}

impl Login {
    fn new(
        pin: Vec<u8>,
        user: String,
        password: Vec<u8>,
        width: u16,
        height: u16,
        security: RdpSecurity,
        shared_file: Option<Vec<u8>>,
    ) -> Result<Self> {
        let password = Zeroizing::new(password);
        let shared_file = shared_file.map(Zeroizing::new);
        let pin: [u8; 32] = pin.try_into().map_err(|_| Trust)?;
        if pin == [0; 32] {
            return Err(Trust);
        }
        if !(640..=1920).contains(&width)
            || !width.is_multiple_of(4)
            || !(480..=1200).contains(&height)
            || !options::valid_user(&user)
            || shared_file
                .as_ref()
                .is_some_and(|file| !(1..=1_048_576).contains(&file.len()))
            || !(1..=512).contains(&password.len())
            || password.iter().any(|b| matches!(b, b'\r' | b'\n' | 0))
            || std::str::from_utf8(&password).is_err()
        {
            return Err(Failed);
        }
        Ok(Self {
            security,
            clipboard: None,
            audio: None,
            shared_file,
            pin,
            user,
            password,
            size: Size::checked(width, height)?,
        })
    }
}

// This transport emits Fast-Path input only. Unicode is independently
// negotiated; a server without it can still accept taps and special keys.
fn controls(flags: InputFlags, interactive: bool) -> Result<Controls> {
    if !interactive {
        return Ok(Controls::ViewOnly);
    }
    if !flags.intersects(InputFlags::FASTPATH_INPUT | InputFlags::FASTPATH_INPUT_2) {
        return Err(Failed);
    }
    Ok(if flags.contains(InputFlags::UNICODE) {
        Controls::Text
    } else {
        Controls::Keys
    })
}

fn offer_transport(protocol: SecurityProtocol, channel_id: Option<u16>) -> bool {
    protocol == SecurityProtocol::HYBRID_EX && channel_id.is_some_and(|id| id != 0)
}

#[uniffi::export]
impl Session {
    pub async fn test_rdp_transport(
        self: Arc<Self>,
        expected_sha256: Vec<u8>,
        security: RdpSecurity,
    ) -> Result<()> {
        let pin: [u8; 32] = expected_sha256.try_into().map_err(|_| Trust)?;
        if pin == [0; 32] {
            return Err(Trust);
        }
        if !self.connected() {
            return Err(Offline);
        }
        scoped(async move {
            let open = async {
                let channel = self
                    .handle
                    .channel_open_direct_tcpip(LOOPBACK, 3389, LOOPBACK, 0)
                    .await
                    .map_err(|_| Offline)?;
                let lease = Route::new(Arc::new({
                    let owner = self.clone();
                    move || owner.connected()
                }));
                handshake::test_transport(lease.guard(channel.into_stream()), security, pin).await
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

    // Keep the ephemeral password out of Kotlin data classes and their toString().
    #[expect(
        clippy::too_many_arguments,
        reason = "Keep ephemeral credentials out of a Kotlin data class"
    )]
    pub async fn open_rdp(
        self: Arc<Self>,
        expected_sha256: Vec<u8>,
        user: String,
        password: Vec<u8>,
        width: u16,
        height: u16,
        interactive: bool,
        security: RdpSecurity,
        clipboard: bool,
        audio: bool,
        shared_file: Option<Vec<u8>>,
        image_mode: RdpImageMode,
    ) -> Result<Arc<DesktopViewer>> {
        let mut login = Login::new(
            expected_sha256,
            user,
            password,
            width,
            height,
            security,
            shared_file,
        )?;
        let image_preview = image_mode == RdpImageMode::Preview;
        let image_offer = image_mode == RdpImageMode::Offer;
        if (clipboard || image_preview) && !interactive
            || image_preview && login.shared_file.is_some()
            || image_offer
                && (clipboard || login.shared_file.is_some() || security != RdpSecurity::Nla)
        {
            return Err(Permission);
        }
        if !self.connected() {
            return Err(Offline);
        }
        let offer_account = image_offer.then(|| login.user.clone());
        let clipboard = if image_offer {
            Some(Clipboard::rdp_image_offer())
        } else {
            (clipboard || image_preview).then(|| Clipboard::rdp(clipboard, image_preview))
        };
        login.clipboard = clipboard.clone();
        let audio = audio.then(Playback::new);
        login.audio = audio.clone();
        scoped(async move {
            let open = async {
                let channel = self
                    .handle
                    .channel_open_direct_tcpip(LOOPBACK, 3389, LOOPBACK, 0)
                    .await
                    .map_err(|_| Offline)?;
                let owner = self.clone();
                let lease = self.clone();
                let route = Route::new(Arc::new(move || owner.connected()));
                let (framed, result) =
                    handshake::connect(route.guard(channel.into_stream()), login).await?;
                let size = Size::checked(result.desktop_size.width, result.desktop_size.height)?;
                let controls = controls(result.input_flags, interactive)?;
                let io_channel = result.io_channel_id;
                if let Some(output) = &audio
                    && result
                        .static_channels
                        .get_channel_id_by_type::<ironrdp::rdpsnd::client::Rdpsnd>()
                        .is_none()
                {
                    output.stop();
                }
                // Pinned CredSSP requires the explicit EarlyUserAuthResult for
                // HYBRID_EX. Plain HYBRID may still view but never offers a photo.
                let offer_account = offer_account
                    .filter(|_| {
                        offer_transport(
                            result.selected_protocol,
                            clipboard::image_channel_id(&result.static_channels),
                        )
                    })
                    .map(|account| (account, result.share_id));
                let image_channel = image_preview
                    .then(|| clipboard::image_channel_id(&result.static_channels))
                    .flatten();
                let stage = screen::stage(result);
                route.run(
                    size,
                    controls,
                    clipboard,
                    audio,
                    async move { lease.until_retired().await },
                    move |requests| {
                        screen::serve(
                            framed,
                            stage,
                            size,
                            io_channel,
                            image_channel,
                            offer_account,
                            requests,
                        )
                    },
                )
            };
            tokio::select! {
                biased;
                _ = self.until_retired() => Err(Offline),
                result = timeout(Duration::from_secs(25), open) => result.unwrap_or(Err(Offline)),
            }
        })
        .await
        .map_err(|_| Offline)?
    }
}
