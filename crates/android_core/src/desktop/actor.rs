//! A single owner drops both halves on cancellation. Frame requests and
//! input have separate bounded queues: a still desktop must not block taps.
use super::{
    Offline, Result,
    protocol::{self, Size, VncRect},
};
use std::time::Duration;
use tokio::{
    io::{self, AsyncRead, AsyncWrite, AsyncWriteExt},
    sync::{Mutex, mpsc, oneshot},
    time::timeout,
};

pub(super) type Reply<T> = oneshot::Sender<Result<T>>;
pub(super) type Input = (Vec<u8>, Reply<()>);

async fn deliver<T>(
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

pub(super) async fn serve(
    stream: impl AsyncRead + AsyncWrite + Unpin,
    size: Size,
    mut frames: mpsc::Receiver<Reply<Vec<VncRect>>>,
    mut events: mpsc::Receiver<Input>,
) {
    let (mut reader, writer) = io::split(stream);
    let writer = Mutex::new(writer);
    let updates = async {
        let mut pending = false;
        let mut incremental = false;
        while let Some(reply) = frames.recv().await {
            let poll = async {
                if !pending {
                    let request = size.request(incremental);
                    writer
                        .lock()
                        .await
                        .write_all(&request)
                        .await
                        .map_err(|_| Offline)?;
                    incremental = true;
                }
                let frame = protocol::update(&mut reader, size).await?;
                pending = frame.is_none();
                Ok(frame.unwrap_or_default())
            };
            if !deliver(reply, 15, poll).await {
                break;
            }
        }
    };
    let input = async {
        while let Some((packet, reply)) = events.recv().await {
            let write = async {
                writer
                    .lock()
                    .await
                    .write_all(&packet)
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
