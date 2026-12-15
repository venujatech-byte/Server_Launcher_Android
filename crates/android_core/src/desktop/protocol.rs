//! RFB 3.8 subset for the authenticated SSH channel. The challenge exchange
//! follows materaudit/shared/remote_desktop/vnc/protocol.rs. Classic VNC is
//! not secure by itself; this module has no socket or unencrypted fallback.
use super::{Failed, Offline, Permission, Result, Trust};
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
const MAX_PIXELS: usize = 2_359_296;
const MAX_RECTS: u16 = 1024;
// SetPixelFormat: little endian 32-bit true color. SetEncodings: Raw only.
const FORMAT: [u8; 28] = [
    0, 0, 0, 0, 32, 24, 0, 1, 0, 255, 0, 255, 0, 255, 16, 8, 0, 0, 0, 0, 2, 0, 0, 1, 0, 0, 0, 0,
];

#[derive(uniffi::Record)]
pub struct VncRect {
    pub x: u16,
    pub y: u16,
    pub width: u16,
    pub height: u16,
    pub bgra: Vec<u8>,
}

#[derive(Clone, Copy)]
pub(super) struct Size(pub u16, pub u16);

impl Size {
    fn checked(width: u16, height: u16) -> Result<Self> {
        if !(1..=4096).contains(&width)
            || !(1..=4096).contains(&height)
            || usize::from(width) * usize::from(height) > MAX_PIXELS
        {
            return Err(Failed);
        }
        Ok(Self(width, height))
    }

    pub(super) fn request(self, incremental: bool) -> [u8; 10] {
        let [a, b] = self.0.to_be_bytes();
        let [c, d] = self.1.to_be_bytes();
        [3, u8::from(incremental), 0, 0, 0, 0, a, b, c, d]
    }
}

async fn discard(reader: &mut (impl AsyncRead + Unpin), length: u32, max: u32) -> Result<()> {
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

async fn login(
    io: &mut (impl AsyncRead + AsyncWrite + Unpin),
    password: Zeroizing<Vec<u8>>,
) -> Result<()> {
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

pub(super) async fn handshake(
    io: &mut (impl AsyncRead + AsyncWrite + Unpin),
    password: Zeroizing<Vec<u8>>,
) -> Result<Size> {
    login(io, password).await?;
    if io.read_u32().await.map_err(|_| Offline)? != 0 {
        return Err(Permission);
    }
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

// None means the existing request is still outstanding. The one-byte idle
// wait can time out safely; any error after consuming a message is terminal.
pub(super) async fn update(
    reader: &mut (impl AsyncRead + Unpin),
    size: Size,
) -> Result<Option<Vec<VncRect>>> {
    match timeout(Duration::from_secs(1), reader.read_u8()).await {
        Err(_) | Ok(Ok(2)) => return Ok(None), // Idle or bell.
        Ok(Ok(3)) => {
            let mut padding = [0; 3];
            reader.read_exact(&mut padding).await.map_err(|_| Offline)?;
            let length = reader.read_u32().await.map_err(|_| Offline)?;
            discard(reader, length, 64 * 1024).await?; // Never import server clipboard.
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
    let mut budget = MAX_PIXELS;
    let mut rectangles = Vec::with_capacity(usize::from(count));
    for _ in 0..count {
        let x = reader.read_u16().await.map_err(|_| Offline)?;
        let y = reader.read_u16().await.map_err(|_| Offline)?;
        let width = reader.read_u16().await.map_err(|_| Offline)?;
        let height = reader.read_u16().await.map_err(|_| Offline)?;
        let encoding = reader.read_u32().await.map_err(|_| Offline)?;
        if encoding != 0
            || width == 0
            || height == 0
            || x.checked_add(width).ok_or(Failed)? > size.0
            || y.checked_add(height).ok_or(Failed)? > size.1
        {
            return Err(Failed);
        }
        let pixels = usize::from(width) * usize::from(height);
        budget = budget.checked_sub(pixels).ok_or(Failed)?;
        let mut bgra = vec![0; pixels * 4];
        reader.read_exact(&mut bgra).await.map_err(|_| Offline)?;
        for alpha in bgra[3..].iter_mut().step_by(4) {
            *alpha = 255;
        }
        rectangles.push(VncRect {
            x,
            y,
            width,
            height,
            bgra,
        });
    }
    Ok(Some(rectangles))
}
