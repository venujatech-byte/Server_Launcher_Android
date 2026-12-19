//! RFB 3.8 subset for the authenticated SSH channel. The challenge exchange
//! follows materaudit/shared/remote_desktop/vnc/protocol.rs. Classic VNC is
//! not secure by itself; this module has no socket or unencrypted fallback.
use super::{DesktopPoint, DesktopRect, Failed, Input, Offline, Permission, Result, Size, Trust};
use des::{
    Des,
    cipher::{BlockCipherEncrypt, KeyInit},
};
use std::time::Duration;
use tokio::{
    io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt},
    time::timeout,
};
use zeroize::Zeroizing;

const VERSION: &[u8; 12] = b"RFB 003.008\n";
const MAX_RECTS: u16 = 1024;
// SetPixelFormat: little endian 32-bit true color. SetEncodings: Raw only.
const FORMAT: [u8; 28] = [
    0, 0, 0, 0, 32, 24, 0, 1, 0, 255, 0, 255, 0, 255, 16, 8, 0, 0, 0, 0, 2, 0, 0, 1, 0, 0, 0, 0,
];
// RFC 6143 section 7.5.2: preference list CopyRect (1), with Raw (0) retained.
pub(super) const COPY_ENCODINGS: [u8; 12] = [2, 0, 0, 2, 0, 0, 0, 1, 0, 0, 0, 0];

impl Size {
    pub(super) fn request(self, incremental: bool) -> [u8; 10] {
        let [a, b] = self.0.to_be_bytes();
        let [c, d] = self.1.to_be_bytes();
        [3, u8::from(incremental), 0, 0, 0, 0, a, b, c, d]
    }
}

pub(super) async fn discard(
    reader: &mut (impl AsyncRead + Unpin),
    length: u32,
    max: u32,
) -> Result<()> {
    if length > max {
        return Err(Failed);
    }
    let length = u64::from(length);
    let bytes = tokio::io::copy(&mut reader.take(length), &mut tokio::io::sink())
        .await
        .map_err(|_| Offline)?;
    if bytes != length {
        return Err(Offline);
    }
    Ok(())
}

/// Negotiate RFB 3.8 and inspect the advertised methods without choosing one.
pub(super) async fn verify_offer(io: &mut (impl AsyncRead + AsyncWrite + Unpin)) -> Result<()> {
    let mut version = [0; 12];
    io.read_exact(&mut version).await.map_err(|_| Offline)?;
    if &version != VERSION {
        return Err(Failed);
    }
    io.write_all(VERSION).await.map_err(|_| Offline)?;
    let count = io.read_u8().await.map_err(|_| Offline)?;
    let mut methods = [0; 255];
    let offered = &mut methods[..usize::from(count)];
    io.read_exact(offered).await.map_err(|_| Offline)?;
    if !offered.contains(&2) {
        return Err(Trust);
    }
    Ok(())
}

async fn login(
    io: &mut (impl AsyncRead + AsyncWrite + Unpin),
    password: Zeroizing<Vec<u8>>,
) -> Result<()> {
    verify_offer(io).await?;
    io.write_u8(2).await.map_err(|_| Offline)?;
    let mut response = Zeroizing::new([0; 16]);
    io.read_exact(&mut *response).await.map_err(|_| Offline)?;
    let mut key = Zeroizing::new([0; 8]);
    for (dest, src) in key.iter_mut().zip(password.iter()) {
        *dest = src.reverse_bits();
    }
    drop(password);
    let cipher = Des::new((&*key).into());
    for chunk in response.as_chunks_mut::<8>().0 {
        cipher.encrypt_block(chunk.into());
    }
    io.write_all(&*response).await.map_err(|_| Offline)
}

/// Explicit password test ends at SecurityResult, before the ClientInit
/// that would join a desktop and request framebuffer access.
pub(super) async fn verify_login(
    io: &mut (impl AsyncRead + AsyncWrite + Unpin),
    password: Zeroizing<Vec<u8>>,
) -> Result<()> {
    login(io, password).await?;
    if io.read_u32().await.map_err(|_| Offline)? != 0 {
        return Err(Permission);
    }
    Ok(())
}

pub(super) async fn handshake(
    io: &mut (impl AsyncRead + AsyncWrite + Unpin),
    password: Zeroizing<Vec<u8>>,
) -> Result<Size> {
    verify_login(io, password).await?;
    io.write_u8(1).await.map_err(|_| Offline)?; // Share; don't evict existing viewers.
    let width = io.read_u16().await.map_err(|_| Offline)?;
    let height = io.read_u16().await.map_err(|_| Offline)?;
    let size = Size::checked(width, height)?;
    let mut server_format = [0; 16];
    io.read_exact(&mut server_format)
        .await
        .map_err(|_| Offline)?;
    let name_length = io.read_u32().await.map_err(|_| Offline)?;
    discard(io, name_length, 4096).await?;
    io.write_all(&FORMAT).await.map_err(|_| Offline)?;
    Ok(size)
}

fn fits(size: Size, x: u16, y: u16, width: u16, height: u16) -> bool {
    width != 0
        && height != 0
        && width <= size.0.saturating_sub(x)
        && height <= size.1.saturating_sub(y)
}

// None means the existing request is still outstanding. The one-byte idle
// wait can time out safely; any error after consuming a message is terminal.
pub(super) async fn update(
    reader: &mut (impl AsyncRead + Unpin),
    size: Size,
    copy_rect: bool,
    clipboard: Option<&super::clipboard::Clipboard>,
) -> Result<Option<Vec<DesktopRect>>> {
    match timeout(Duration::from_secs(1), reader.read_u8()).await {
        Err(_) | Ok(Ok(2)) => return Ok(None), // Idle or bell.
        Ok(Ok(3)) => {
            super::cut_text::incoming(reader, clipboard).await?;
            return Ok(None);
        }
        Ok(Ok(0)) => {}
        Ok(Ok(_)) => return Err(Failed),
        Ok(Err(_)) => return Err(Offline),
    }
    reader.read_u8().await.map_err(|_| Offline)?;
    let count = reader.read_u16().await.map_err(|_| Offline)?;
    if count > MAX_RECTS {
        return Err(Failed);
    }
    let mut budget = super::MAX_PIXELS;
    let mut rectangles = Vec::with_capacity(usize::from(count));
    for _ in 0..count {
        let x = reader.read_u16().await.map_err(|_| Offline)?;
        let y = reader.read_u16().await.map_err(|_| Offline)?;
        let width = reader.read_u16().await.map_err(|_| Offline)?;
        let height = reader.read_u16().await.map_err(|_| Offline)?;
        let encoding = reader.read_u32().await.map_err(|_| Offline)?;
        if !fits(size, x, y, width, height) {
            return Err(Failed);
        }
        let pixels = usize::from(width) * usize::from(height);
        budget = budget.checked_sub(pixels).ok_or(Failed)?;
        let (bgra, copy_from) = match encoding {
            0 => {
                let mut bgra = vec![0; pixels * 4];
                reader.read_exact(&mut bgra).await.map_err(|_| Offline)?;
                for alpha in bgra[3..].iter_mut().step_by(4) {
                    *alpha = 255;
                }
                (bgra, None)
            }
            1 if copy_rect => {
                let x = reader.read_u16().await.map_err(|_| Offline)?;
                let y = reader.read_u16().await.map_err(|_| Offline)?;
                if !fits(size, x, y, width, height) {
                    return Err(Failed);
                }
                (Vec::new(), Some(DesktopPoint { x, y }))
            }
            _ => return Err(Failed),
        };
        // Preserve wire order. RFC 6143 §7.7.2 recommends independent
        // sources; if a prior rect changes the source, use current pixels.
        rectangles.push(DesktopRect {
            x,
            y,
            width,
            height,
            bgra,
            copy_from,
        });
    }
    Ok(Some(rectangles))
}

impl Input {
    pub(super) fn rfb(self) -> Vec<u8> {
        let key = |keysym: u32| {
            let [a, b, c, d] = keysym.to_be_bytes();
            [4, 1, 0, 0, a, b, c, d, 4, 0, 0, 0, a, b, c, d]
        };
        match self {
            Self::Click { x, y, button } => {
                let [a, b] = x.to_be_bytes();
                let [c, d] = y.to_be_bytes();
                vec![5, 1 << (button - 1), a, b, c, d, 5, 0, a, b, c, d]
            }
            Self::MovePointer { x, y } => {
                let [a, b] = x.to_be_bytes();
                let [c, d] = y.to_be_bytes();
                vec![5, 0, a, b, c, d]
            }
            Self::Press(keysym) => key(keysym).to_vec(),
            Self::SwitchWindows => vec![
                4, 1, 0, 0, 0, 0, 0xff, 0xe9, // Left Alt make.
                4, 1, 0, 0, 0, 0, 0xff, 0x09, // Tab make.
                4, 0, 0, 0, 0, 0, 0xff, 0x09, // Tab break.
                4, 0, 0, 0, 0, 0, 0xff, 0xe9, // Left Alt break.
            ],
            Self::TerminalShortcut => vec![
                4, 1, 0, 0, 0, 0, 0xff, 0xe3, // Left Ctrl make.
                4, 1, 0, 0, 0, 0, 0xff, 0xe9, // Left Alt make.
                4, 1, 0, 0, 0, 0, 0, b't', // T make.
                4, 0, 0, 0, 0, 0, 0, b't', // T break.
                4, 0, 0, 0, 0, 0, 0xff, 0xe9, // Left Alt break.
                4, 0, 0, 0, 0, 0, 0xff, 0xe3, // Left Ctrl break.
            ],
            Self::PasteClipboard => vec![
                4, 1, 0, 0, 0, 0, 0xff, 0xe3, // Left Ctrl make.
                4, 1, 0, 0, 0, 0, 0, b'v', // V make.
                4, 0, 0, 0, 0, 0, 0, b'v', // V break.
                4, 0, 0, 0, 0, 0, 0xff, 0xe3, // Left Ctrl break.
            ],
            Self::Text(chars) => {
                let mut bytes = Vec::with_capacity(16 * chars.len());
                for &ch in chars.iter() {
                    // X11 Latin-1 or a Unicode keysym, not a special key.
                    let code = u32::from(ch);
                    bytes.extend(key(if code <= 0xff {
                        code
                    } else {
                        0x0100_0000 | code
                    }));
                }
                bytes
            }
        }
    }
}
