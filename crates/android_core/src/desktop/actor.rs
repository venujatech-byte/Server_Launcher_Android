//! A single owner drops both halves on cancellation. Frame requests and
//! input have separate bounded queues: a still desktop must not block taps.
use super::{Offline, Reply, Requests, Result, Size, clipboard::Transfer, cut_text, protocol};
use std::time::Duration;
use tokio::{
    io::{self, AsyncRead, AsyncWrite, AsyncWriteExt},
    sync::Mutex,
    time::timeout,
};

pub(crate) async fn deliver<T>(
    mut reply: Reply<T>,
    seconds: u64,
    operation: impl Future<Output = Result<T>>,
) -> bool {
    let result = tokio::select! {
        biased;
        _ = reply.closed() => return false,
        result = timeout(Duration::from_secs(seconds), operation) => result.unwrap_or(Err(Offline)),
    };
    let ok = result.is_ok();
    reply.send(result).is_ok() && ok
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum CopyRect {
    AwaitingRaw,
    Ready,
    Advertised,
}

pub(super) async fn serve(
    stream: impl AsyncRead + AsyncWrite + Unpin,
    size: Size,
    requests: Requests,
) {
    let Requests {
        mut frames,
        mut events,
        clipboard,
    } = requests;
    let (mut reader, writer) = io::split(stream);
    let writer = Mutex::new(writer);
    let updates = async {
        let mut pending = false;
        let mut incremental = false;
        let mut copy_rect = CopyRect::AwaitingRaw;
        while let Some(reply) = frames.recv().await {
            let poll = async {
                // Share the active viewer pump; a dormant screen never
                // consumes a request or sends anything in the background.
                if let Some(Transfer::Offer(text, ack)) = clipboard
                    .as_ref()
                    .and_then(|c| c.take_if(|r| matches!(r, Transfer::Offer(..))))
                {
                    cut_text::offer(&mut *writer.lock().await, text, ack).await?;
                }
                if !pending {
                    let mut writer = writer.lock().await;
                    if incremental && copy_rect == CopyRect::Ready {
                        writer
                            .write_all(&protocol::COPY_ENCODINGS)
                            .await
                            .map_err(|_| Offline)?;
                        copy_rect = CopyRect::Advertised;
                    }
                    writer
                        .write_all(&size.request(incremental))
                        .await
                        .map_err(|_| Offline)?;
                    incremental = true;
                }
                let frame = protocol::update(
                    &mut reader,
                    size,
                    copy_rect == CopyRect::Advertised,
                    clipboard.as_deref(),
                )
                .await?;
                pending = frame.is_none();
                if copy_rect == CopyRect::AwaitingRaw
                    && let Some([rect]) = frame.as_deref()
                    && rect.copy_from.is_none()
                    && (rect.x, rect.y, rect.width, rect.height) == (0, 0, size.0, size.1)
                {
                    // The UI paints each delivered frame before its next pull.
                    // A failed or canceled delivery ends this actor instead.
                    copy_rect = CopyRect::Ready;
                }
                Ok(frame.unwrap_or_default())
            };
            if !deliver(reply, 15, poll).await {
                break;
            }
        }
    };
    let input = async {
        while let Some((event, reply)) = events.recv().await {
            let write = async {
                writer
                    .lock()
                    .await
                    .write_all(&zeroize::Zeroizing::new(event.rfb()))
                    .await
                    .map_err(|_| Offline)
            };
            if !deliver(reply, 3, write).await {
                break;
            }
        }
    };
    tokio::select! {
        _ = updates => {}
        _ = input => {}
    }
}
