//! RFB 3.8 clipboard messages are Latin-1. Never claim Extended Clipboard
//! support, replace unrepresentable characters or retain unsolicited text.
use super::{
    Offline, Result,
    clipboard::{Clipboard, MAX_CHARS, Receipt, Transfer},
    protocol::discard,
};
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use zeroize::Zeroizing;

pub(super) async fn offer(
    writer: &mut (impl AsyncWrite + Unpin),
    text: Zeroizing<String>,
    reply: tokio::sync::oneshot::Sender<bool>,
) -> Result<()> {
    if reply.is_closed() {
        return Ok(());
    }
    let count = text.chars().count();
    let mut packet = Zeroizing::new(Vec::with_capacity(count + 8));
    packet.extend([6, 0, 0, 0]); // ClientCutText
    packet.extend((count as u32).to_be_bytes());
    for ch in text.chars() {
        let Ok(byte) = u8::try_from(ch) else {
            let _ = reply.send(false);
            return Ok(());
        };
        packet.push(byte);
    }
    writer.write_all(&packet).await.map_err(|_| Offline)?;
    let _ = reply.send(true);
    Ok(())
}

fn claim(clipboard: Option<&Clipboard>) -> Option<Receipt> {
    let request = clipboard?.take_if(|r| matches!(r, Transfer::Receive(_)))?;
    match request {
        Transfer::Receive(tx) if !tx.is_closed() => Some(tx),
        _ => None,
    }
}

pub(super) async fn incoming(
    reader: &mut (impl AsyncRead + Unpin),
    clipboard: Option<&Clipboard>,
) -> Result<()> {
    let waiting = claim(clipboard);
    reader.read_exact(&mut [0; 3]).await.map_err(|_| Offline)?;
    let length = reader.read_u32().await.map_err(|_| Offline)?;
    let Some(reply) = waiting else {
        return discard(reader, length, 64 * 1024).await;
    };
    let value = if (1..=MAX_CHARS as u32).contains(&length) {
        let mut raw = Zeroizing::new(vec![0; length as usize]);
        reader.read_exact(&mut raw).await.map_err(|_| Offline)?;
        let chars = raw.iter().copied().map(char::from);
        (!chars.clone().any(crate::tasks::hidden))
            .then(|| Zeroizing::new(chars.collect::<String>().into_bytes()))
    } else {
        discard(reader, length, 64 * 1024).await?;
        None
    };
    let _ = reply.send(value);
    Ok(())
}
