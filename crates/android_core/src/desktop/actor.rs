//! A single owner drops both halves on cancellation. Frame requests and
//! input have separate bounded queues: a still desktop must not block taps.
use super::{Offline, Reply, Requests, Result, Size, protocol};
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

pub(super) async fn serve(
    stream: impl AsyncRead + AsyncWrite + Unpin,
    size: Size,
    requests: Requests,
) {
    let Requests {
        mut frames,
        mut events,
    } = requests;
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
