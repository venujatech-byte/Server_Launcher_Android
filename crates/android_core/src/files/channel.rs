//! Fuse all SFTP operations, including the protocol writer queue, to the SSH owner's lifetime.
use std::{
    io::{Error, ErrorKind, Result},
    pin::Pin,
    task::{Context, Poll},
};
use tokio::io::{AsyncRead, AsyncWrite, ReadBuf};

pub(super) struct LiveChannel<T, F>(pub T, pub F);

impl<T: AsyncRead + Unpin, F: Fn() -> bool + Unpin> AsyncRead for LiveChannel<T, F> {
    fn poll_read(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &mut ReadBuf<'_>,
    ) -> Poll<Result<()>> {
        if !(self.1)() {
            return Poll::Ready(Err(Error::from(ErrorKind::NotConnected)));
        }
        Pin::new(&mut self.0).poll_read(cx, buf)
    }
}

impl<T: AsyncWrite + Unpin, F: Fn() -> bool + Unpin> AsyncWrite for LiveChannel<T, F> {
    fn poll_write(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &[u8],
    ) -> Poll<Result<usize>> {
        if !(self.1)() {
            return Poll::Ready(Err(Error::from(ErrorKind::NotConnected)));
        }
        Pin::new(&mut self.0).poll_write(cx, buf)
    }

    fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Result<()>> {
        if !(self.1)() {
            return Poll::Ready(Err(Error::from(ErrorKind::NotConnected)));
        }
        Pin::new(&mut self.0).poll_flush(cx)
    }

    fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Result<()>> {
        Pin::new(&mut self.0).poll_shutdown(cx)
    }
}

#[tokio::test]
async fn retirement_blocks_further_io_including_already_queued_bytes() {
    use std::sync::atomic::{AtomicBool, Ordering};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    let live = AtomicBool::new(true);
    let (source, mut receiver) = tokio::io::duplex(1024);
    let mut guarded = LiveChannel(source, || live.load(Ordering::Acquire));
    guarded.write_all(b"ok").await.unwrap();
    receiver.write_all(b"queued").await.unwrap();
    live.store(false, Ordering::Release);
    assert_eq!(
        guarded.write_all(b"blocked").await.unwrap_err().kind(),
        ErrorKind::NotConnected
    );
    assert_eq!(
        guarded.read_u8().await.unwrap_err().kind(),
        ErrorKind::NotConnected
    );
    guarded.shutdown().await.unwrap();
    let mut out = Vec::new();
    receiver.read_to_end(&mut out).await.unwrap();
    assert_eq!(out, b"ok");
}
