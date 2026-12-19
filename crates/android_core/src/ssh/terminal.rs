//! A user-opened SSH PTY bound to one verified Session. No implicit commands.
mod display;
#[cfg(test)]
mod lab;
mod paint;

use super::{Failed, Offline, Permission, RemoteError, Session, Trust};
use crate::{RUNTIME, tasks::hidden};
use display::{CHUNK, End, Output};
use paint::Display;
use russh::{Channel, ChannelMsg, ChannelReadHalf, ChannelWriteHalf, client};
use std::{
    sync::{
        Arc, Weak,
        atomic::Ordering::{AcqRel, Acquire, Release},
    },
    time::Duration,
};
use tokio::{
    sync::{Mutex, mpsc, oneshot, watch},
    time::{Instant, timeout, timeout_at},
};
use zeroize::Zeroizing;

type Result<T> = std::result::Result<T, RemoteError>;
type Shell = Channel<client::Msg>;
const OPEN: Duration = Duration::from_secs(10);
const IDLE: Duration = Duration::from_secs(300);
const WRITE: Duration = Duration::from_secs(3);
const CLOSE: Duration = Duration::from_secs(1);
const INPUT_BYTES: usize = 1024;
const TERMINAL_LEASE_LIMIT: usize = 3;
// Charge each data packet so invisible/tiny output cannot monopolize a worker.
const OUTPUT_RATE: usize = 512 * 1024;

/// Only display foreground color: no links, control codes, or events.
#[derive(uniffi::Record)]
pub struct TerminalColor {
    pub start: u32,
    pub end: u32,
    pub palette: u8,
}

#[derive(uniffi::Record)]
pub struct TerminalDisplay {
    pub text: String,
    pub colors: Vec<TerminalColor>,
}

#[derive(Clone, Copy, uniffi::Enum)]
pub enum TerminalKey {
    Enter,
    Erase,
    Interrupt,
    Tab,
    Escape,
    Up,
    Down,
    Left,
    Right,
    Home,
    End,
    PageUp,
    PageDown,
    CtrlLeft,
    CtrlRight,
    AltLeft,
    AltRight,
}

impl TerminalKey {
    // Only named keyboard gestures can emit control bytes. send_text stays
    // ordinary UTF-8, and TERM=dumb remains advertised. Only foreground color may be rendered.
    fn bytes(self) -> &'static [u8] {
        match self {
            Self::Enter => b"\r",
            Self::Erase => b"\x7f",
            Self::Interrupt => b"\x03",
            Self::Tab => b"\t",
            Self::Escape => b"\x1b",
            Self::Up => b"\x1b[A",
            Self::Down => b"\x1b[B",
            Self::Left => b"\x1b[D",
            Self::Right => b"\x1b[C",
            Self::Home => b"\x1b[H",
            Self::End => b"\x1b[F",
            Self::PageUp => b"\x1b[5~",
            Self::PageDown => b"\x1b[6~",
            Self::CtrlLeft => b"\x1b[1;5D",
            Self::CtrlRight => b"\x1b[1;5C",
            Self::AltLeft => b"\x1b[1;3D",
            Self::AltRight => b"\x1b[1;3C",
        }
    }
}

struct Lease(Arc<Session>);

impl Drop for Lease {
    fn drop(&mut self) {
        let previous = self.0.terminal_leases.fetch_sub(1, Release);
        debug_assert!((1..=TERMINAL_LEASE_LIMIT).contains(&previous));
    }
}

struct Write {
    data: Zeroizing<Vec<u8>>,
    reply: oneshot::Sender<Result<()>>,
}

#[derive(uniffi::Object)]
pub struct SshTerminal {
    owner: Weak<Session>,
    stop: watch::Sender<bool>,
    keys: mpsc::Sender<Write>,
    output: Arc<Output>,
    reading: Mutex<()>,
    writing: Mutex<()>,
}

fn live(owner: &Session, stop: &watch::Receiver<bool>) -> bool {
    !*stop.borrow() && owner.connected()
}

async fn revoked(owner: &Session, stop: &mut watch::Receiver<bool>) {
    if live(owner, stop) {
        tokio::select! {
            _ = stop.changed() => {}
            _ = owner.until_retired() => {}
        }
    }
}

fn ordinary(data: &[u8]) -> bool {
    (1..=INPUT_BYTES).contains(&data.len())
        && std::str::from_utf8(data).is_ok_and(|text| !text.contains(hidden))
}

fn modified_letter(letter: u8, ctrl: bool, alt: bool) -> Option<Zeroizing<Vec<u8>>> {
    if !letter.is_ascii_alphabetic() || (!ctrl && !alt) {
        return None;
    }
    let byte = if ctrl {
        letter.to_ascii_uppercase() & 0x1f
    } else {
        letter
    };
    let mut output = Zeroizing::new(Vec::with_capacity(if alt { 2 } else { 1 }));
    if alt {
        output.push(0x1b);
    }
    output.push(byte);
    Some(output)
}

#[uniffi::export]
impl Session {
    pub async fn open_terminal(self: Arc<Self>) -> Result<Arc<SshTerminal>> {
        if !self.connected() {
            return Err(Trust);
        }
        self.terminal_leases
            .fetch_update(AcqRel, Acquire, |count| {
                (count < TERMINAL_LEASE_LIMIT).then_some(count + 1)
            })
            .map_err(|_| Failed)?;
        let lease = Lease(self.clone());
        let (stop, retired) = watch::channel(false);
        let (keys, input) = mpsc::channel(1);
        let (ready, acknowledged) = oneshot::channel();
        let terminal = Arc::new(SshTerminal {
            owner: Arc::downgrade(&self),
            stop,
            keys,
            output: Arc::default(),
            reading: Mutex::new(()),
            writing: Mutex::new(()),
        });
        // A cancelled UniFFI open drops the sole terminal handle and signals this
        // actor. Never leave an opening task waiting for a silent peer indefinitely.
        drop(RUNTIME.spawn(serve(lease, retired, input, terminal.output.clone(), ready)));
        acknowledged.await.map_err(|_| Offline)??;
        if !live(&self, &terminal.stop.subscribe()) {
            return Err(Offline);
        }
        Ok(terminal)
    }
}

#[uniffi::export]
impl SshTerminal {
    pub async fn next_output(self: Arc<Self>) -> Result<Option<String>> {
        Ok(self.next_display().await?.map(|mut frame| {
            // The text-only API remains a static transcript; only the display
            // consumer interprets the bounded active-line carriage return.
            frame.text.retain(|ch| ch != '\r');
            frame.text
        }))
    }

    pub async fn next_display(self: Arc<Self>) -> Result<Option<TerminalDisplay>> {
        let _only = self.reading.try_lock().map_err(|_| Failed)?;
        let owner = self.owner.upgrade().ok_or(Offline)?;
        let mut stop = self.stop.subscribe();
        let result = tokio::select! {
            biased;
            _ = revoked(&owner, &mut stop) => Err(Offline),
            result = self.output.next() => result,
        };
        if !live(&owner, &stop) {
            self.output.finish(End::Lost);
            return Err(Offline);
        }
        result
    }

    pub async fn send_text(self: Arc<Self>, text: Vec<u8>) -> Result<()> {
        let text = Zeroizing::new(text);
        if !ordinary(&text) {
            return Err(Failed);
        }
        self.send(text).await
    }

    pub async fn press(self: Arc<Self>, key: TerminalKey) -> Result<()> {
        self.send(Zeroizing::new(key.bytes().to_vec())).await
    }

    /// Named modifier gesture for one keyboard letter, never an arbitrary
    /// control sequence, pasted escape, or automatic terminal reply.
    pub async fn press_modified_letter(
        self: Arc<Self>,
        letter: u8,
        ctrl: bool,
        alt: bool,
    ) -> Result<()> {
        self.send(modified_letter(letter, ctrl, alt).ok_or(Failed)?)
            .await
    }

    pub fn disconnect(&self) {
        self.stop.send_replace(true);
        self.output.finish(End::Lost);
    }
}

impl Drop for SshTerminal {
    fn drop(&mut self) {
        self.disconnect();
    }
}

impl SshTerminal {
    async fn send(&self, data: Zeroizing<Vec<u8>>) -> Result<()> {
        let _only = self.writing.try_lock().map_err(|_| Failed)?;
        let owner = self.owner.upgrade().ok_or(Offline)?;
        let stop = self.stop.subscribe();
        if !live(&owner, &stop) {
            return Err(Offline);
        }
        let (reply, sent) = oneshot::channel();
        self.keys
            .try_send(Write { data, reply })
            .map_err(|_| Offline)?;
        let result = sent.await.map_err(|_| Offline)?;
        if !live(&owner, &stop) {
            return Err(Offline);
        }
        result
    }
}

async fn ack(shell: &mut Shell) -> Result<()> {
    loop {
        match shell.wait().await {
            Some(ChannelMsg::Success) => return Ok(()),
            Some(ChannelMsg::Failure) => return Err(Permission),
            Some(ChannelMsg::WindowAdjusted { .. }) => {}
            _ => return Err(Failed),
        }
    }
}

async fn handshake(owner: &Session, stop: &watch::Receiver<bool>, shell: &mut Shell) -> Result<()> {
    if !live(owner, stop) {
        return Err(Offline);
    }
    shell
        .request_pty(true, "dumb", 80, 24, 0, 0, &[])
        .await
        .map_err(|_| Offline)?;
    ack(shell).await?;
    if !live(owner, stop) {
        return Err(Offline);
    }
    shell.request_shell(true).await.map_err(|_| Offline)?;
    ack(shell).await
}

async fn serve(
    lease: Lease,
    mut stop: watch::Receiver<bool>,
    input: mpsc::Receiver<Write>,
    output: Arc<Output>,
    ready: oneshot::Sender<Result<()>>,
) {
    let owner = &lease.0;
    let deadline = Instant::now() + OPEN;
    let open = tokio::select! {
        biased;
        _ = revoked(owner, &mut stop) => Err(Offline),
        result = timeout_at(deadline, owner.handle.channel_open_session()) => {
            result.map_err(|_| Offline).and_then(|result| result.map_err(|_| Offline))
        }
    };
    let mut shell = match open {
        Ok(shell) => shell,
        Err(error) => {
            let _ = ready.send(Err(error));
            return;
        }
    };
    let wire_stop = stop.clone();
    let accepted = tokio::select! {
        biased;
        _ = revoked(owner, &mut stop) => Err(Offline),
        result = timeout_at(deadline, handshake(owner, &wire_stop, &mut shell)) => result.unwrap_or(Err(Offline)),
    };
    let accepted = accepted.and_then(|()| live(owner, &stop).then_some(()).ok_or(Offline));
    let ok = accepted.is_ok();
    let adopted = ready.send(accepted).is_ok();
    let (read, write) = shell.split();
    let end = if ok && adopted {
        // No mutex spans I/O. A stalled write cannot delay reading or retirement.
        tokio::select! {
            biased;
            _ = revoked(owner, &mut stop) => End::Lost,
            end = write_input(owner, &wire_stop, &write, input) => end,
            end = read_output(read, &output) => end,
        }
    } else {
        End::Lost
    };
    output.finish(end);
    // No signal, parent connection retirement or subprocess cleanup claim.
    let _ = timeout(CLOSE, async {
        let _ = write.eof().await;
        let _ = write.close().await;
    })
    .await;
}

async fn write_input(
    owner: &Session,
    stop: &watch::Receiver<bool>,
    writer: &ChannelWriteHalf<client::Msg>,
    mut input: mpsc::Receiver<Write>,
) -> End {
    while let Ok(Some(Write { data, mut reply })) = timeout(IDLE, input.recv()).await {
        if !live(owner, stop) || reply.is_closed() {
            return End::Lost;
        }
        let result = tokio::select! {
            biased;
            _ = reply.closed() => return End::Lost,
            result = timeout(WRITE, writer.data(data.as_slice())) => result,
        };
        let ok = matches!(result, Ok(Ok(()))) && live(owner, stop);
        if reply.send(if ok { Ok(()) } else { Err(Offline) }).is_err() || !ok {
            return End::Lost;
        }
    }
    End::Lost
}

async fn read_output(mut reader: ChannelReadHalf, output: &Output) -> End {
    let mut display = Display::default();
    let mut start = Instant::now();
    let mut remaining = OUTPUT_RATE;
    while let Some(message) = reader.wait().await {
        if start.elapsed() >= Duration::from_secs(1) {
            start = Instant::now();
            remaining = OUTPUT_RATE;
        }
        let data = match message {
            ChannelMsg::Data { data } | ChannelMsg::ExtendedData { data, .. } => data,
            ChannelMsg::Eof | ChannelMsg::Close => return End::Normal,
            ChannelMsg::Failure | ChannelMsg::ExitSignal { .. } => return End::Failed,
            _ => continue,
        };
        let Some(left) = remaining.checked_sub(data.len().saturating_add(64)) else {
            return End::Failed;
        };
        remaining = left;
        for chunk in data.chunks(CHUNK) {
            let paint = display.decode(chunk);
            // A running display may briefly fall behind a normal burst. Pause
            // the reader, not the independent writer or revocation branch.
            if !paint.text.is_empty()
                && !output
                    .push(TerminalDisplay {
                        text: paint.text,
                        colors: paint
                            .spans
                            .into_iter()
                            .map(|span| TerminalColor {
                                start: span.start,
                                end: span.end,
                                palette: span.color,
                            })
                            .collect(),
                    })
                    .await
            {
                return End::Failed;
            }
        }
    }
    End::Normal
}

#[test]
fn modified_letters_have_only_the_requested_control_and_escape_bytes() {
    for (letter, ctrl, alt, expected) in [
        (b'a', true, false, b"\x01".as_slice()),
        (b'Z', true, false, b"\x1a".as_slice()),
        (b'Z', false, true, b"\x1bZ".as_slice()),
        (b'c', true, true, b"\x1b\x03".as_slice()),
    ] {
        assert_eq!(
            modified_letter(letter, ctrl, alt).unwrap().as_slice(),
            expected
        );
    }
    for letter in [0, 27, b'0', b' ', 0x80, 0xff] {
        assert!(modified_letter(letter, true, true).is_none());
    }
    assert!(modified_letter(b'a', false, false).is_none());
}
