//! Production transport over duplex only. The fake peer never starts a shell.
use super::{super::Verify, *};
use bytes::Bytes;
use russh::{
    ChannelId,
    keys::{HashAlg, PrivateKey, ssh_key::private::Ed25519Keypair},
    server::{self, Auth, ChannelOpenHandle},
};

const BURST_COUNT: usize = 9;
static BURST: [u8; CHUNK] = {
    let mut data = [b'x'; CHUNK];
    let mut newline = 63;
    while newline < CHUNK {
        data[newline] = b'\n';
        newline += 64;
    }
    data
};

#[derive(Debug, PartialEq, Eq)]
enum Seen {
    Open,
    Pty,
    Shell,
    Input(Vec<u8>),
    TaggedInput(ChannelId, Vec<u8>),
    Close,
    UnexpectedExec,
}

struct Peer {
    seen: mpsc::UnboundedSender<Seen>,
    pty: Option<oneshot::Receiver<bool>>,
    shell: Option<oneshot::Receiver<bool>>,
    close_after_banner: bool,
    burst: bool,
    multiple: bool,
    color: bool,
}

impl Peer {
    fn seen(&self, event: Seen) {
        let _ = self.seen.send(event);
    }
}

impl server::Handler for Peer {
    type Error = russh::Error;

    async fn auth_none(&mut self, user: &str) -> std::result::Result<Auth, Self::Error> {
        assert_eq!(user, "fixture");
        Ok(Auth::Accept)
    }

    async fn channel_open_session(
        &mut self,
        _: Channel<server::Msg>,
        reply: ChannelOpenHandle,
        _: &mut server::Session,
    ) -> std::result::Result<(), Self::Error> {
        self.seen(Seen::Open);
        reply.accept().await;
        Ok(())
    }

    async fn pty_request(
        &mut self,
        channel: ChannelId,
        term: &str,
        cols: u32,
        rows: u32,
        w: u32,
        h: u32,
        modes: &[(russh::Pty, u32)],
        session: &mut server::Session,
    ) -> std::result::Result<(), Self::Error> {
        assert_eq!((term, cols, rows, w, h), ("dumb", 80, 24, 0, 0));
        assert!(modes.is_empty());
        self.seen(Seen::Pty);
        let approved = if let Some(approval) = self.pty.take() {
            approval.await.unwrap_or(false)
        } else {
            self.multiple
        };
        if approved {
            session.channel_success(channel)
        } else {
            session.channel_failure(channel)
        }
    }

    async fn shell_request(
        &mut self,
        channel: ChannelId,
        session: &mut server::Session,
    ) -> std::result::Result<(), Self::Error> {
        self.seen(Seen::Shell);
        let approved = if let Some(approval) = self.shell.take() {
            approval.await.unwrap_or(false)
        } else {
            self.multiple
        };
        if !approved {
            return session.channel_failure(channel);
        }
        session.channel_success(channel)?;
        session.data(channel, Bytes::from_static(b"Caf\xc3"))?;
        session.data(channel, Bytes::from_static(b"\xa9\r\n"))?;
        if self.color {
            session.data(channel, Bytes::from_static(
                b"\x1b]52;c;aGVsbG8=\x07\x1b]8;;https://fixture.invalid\x1b\\\x1b[6n\x1b[c\x1b[31mred\x1b[0m!\r\n",
            ))?;
        }
        if self.burst {
            for _ in 0..BURST_COUNT {
                session.data(channel, Bytes::from_static(&BURST))?;
            }
        }
        if self.close_after_banner {
            session.eof(channel)?;
            session.close(channel)?;
        }
        Ok(())
    }

    async fn data(
        &mut self,
        channel: ChannelId,
        data: &[u8],
        _: &mut server::Session,
    ) -> std::result::Result<(), Self::Error> {
        self.seen(if self.multiple {
            Seen::TaggedInput(channel, data.to_vec())
        } else {
            Seen::Input(data.to_vec())
        });
        Ok(())
    }

    async fn channel_close(
        &mut self,
        _: ChannelId,
        _: &mut server::Session,
    ) -> std::result::Result<(), Self::Error> {
        self.seen(Seen::Close);
        Ok(())
    }

    async fn exec_request(
        &mut self,
        channel: ChannelId,
        _: &[u8],
        session: &mut server::Session,
    ) -> std::result::Result<(), Self::Error> {
        self.seen(Seen::UnexpectedExec);
        session.channel_failure(channel)
    }
}

struct Lab {
    connection: Arc<Session>,
    route: watch::Sender<Option<String>>,
    seen: mpsc::UnboundedReceiver<Seen>,
    pty: Option<oneshot::Sender<bool>>,
    shell: Option<oneshot::Sender<bool>>,
    _peer: server::RunningSession<Peer>,
}

impl Lab {
    async fn new(close_after_banner: bool) -> Self {
        Self::with_burst(close_after_banner, false).await
    }

    async fn with_burst(close_after_banner: bool, burst: bool) -> Self {
        Self::configured(close_after_banner, burst, false).await
    }

    async fn configured(close_after_banner: bool, burst: bool, multiple: bool) -> Self {
        Self::fixture(close_after_banner, burst, multiple, false).await
    }

    async fn fixture(close_after_banner: bool, burst: bool, multiple: bool, color: bool) -> Self {
        let mut seed = Zeroizing::new([0; 32]);
        getrandom::fill(&mut *seed).unwrap();
        let key = PrivateKey::new(Ed25519Keypair::from_seed(&seed).into(), "").unwrap();
        let pin = key.public_key().fingerprint(HashAlg::Sha256).to_string();
        let verify = Verify::require_pin(true, Some(pin)).unwrap();
        let (seen_tx, seen) = mpsc::unbounded_channel();
        let (pty, pty_rx) = oneshot::channel();
        let (shell, shell_rx) = oneshot::channel();
        let fixture = Peer {
            seen: seen_tx,
            pty: Some(pty_rx),
            shell: Some(shell_rx),
            close_after_banner,
            burst,
            multiple,
            color,
        };
        let cfg = server::Config {
            keys: vec![key],
            ..Default::default()
        };
        let (client_side, server_side) = tokio::io::duplex(32 * 1024);
        let (peer, handle) = tokio::join!(
            server::run_stream(Arc::new(cfg), server_side, fixture),
            client::connect_stream(Arc::default(), client_side, verify)
        );
        let mut handle = handle.unwrap();
        assert!(handle.authenticate_none("fixture").await.unwrap().success());
        let (route, active) = watch::channel(Some("fixture".into()));
        Self {
            connection: Arc::new(Session {
                handle,
                latency_ms: 0,
                route: "fixture".into(),
                workspace: "fixture".into(),
                active,
                retired: watch::channel(false).0,
                terminal_leases: Default::default(),
            }),
            route,
            seen,
            pty: Some(pty),
            shell: Some(shell),
            _peer: peer.unwrap(),
        }
    }

    async fn sees(&mut self, expected: Seen) {
        assert_eq!(self.seen.recv().await, Some(expected));
    }

    async fn request(&mut self) -> tokio::task::JoinHandle<Result<Arc<SshTerminal>>> {
        let opening = tokio::spawn(self.connection.clone().open_terminal());
        self.sees(Seen::Open).await;
        self.sees(Seen::Pty).await;
        assert!(!opening.is_finished());
        opening
    }

    async fn allow(
        &mut self,
        opening: tokio::task::JoinHandle<Result<Arc<SshTerminal>>>,
    ) -> Arc<SshTerminal> {
        self.pty.take().unwrap().send(true).unwrap();
        self.sees(Seen::Shell).await;
        assert!(!opening.is_finished());
        self.shell.take().unwrap().send(true).unwrap();
        opening.await.unwrap().unwrap()
    }
}

async fn banner(terminal: &Arc<SshTerminal>) {
    let mut text = String::new();
    while !text.ends_with('\n') {
        text.push_str(&terminal.clone().next_output().await.unwrap().unwrap());
        assert!(text.len() <= 6);
    }
    assert_eq!(text, "Café\n");
}

#[tokio::test]
async fn both_acknowledgements_and_manual_input_on_a_single_channel() {
    timeout(Duration::from_secs(8), async {
        let mut lab = Lab::new(false).await;
        let opening = lab.request().await;
        let terminal = lab.allow(opening).await;
        banner(&terminal).await;
        assert!(matches!(
            terminal.clone().send_text(b"ignored\n".to_vec()).await,
            Err(Failed)
        ));
        terminal
            .clone()
            .send_text("Café".as_bytes().to_vec())
            .await
            .unwrap();
        lab.sees(Seen::Input("Café".as_bytes().to_vec())).await;
        terminal.clone().press(TerminalKey::Enter).await.unwrap();
        lab.sees(Seen::Input(vec![b'\r'])).await;
        terminal
            .clone()
            .press_modified_letter(b'c', true, true)
            .await
            .unwrap();
        lab.sees(Seen::Input(vec![0x1b, 0x03])).await;
        assert!(matches!(
            terminal
                .clone()
                .press_modified_letter(0x1b, true, true)
                .await,
            Err(Failed)
        ));

        terminal.disconnect();
        lab.sees(Seen::Close).await;
        assert!(matches!(terminal.clone().next_output().await, Err(Offline)));
        assert!(matches!(
            terminal.press(TerminalKey::Erase).await,
            Err(Offline)
        ));
        assert!(lab.connection.connected());
        let other = lab.connection.handle.channel_open_session().await.unwrap();
        lab.sees(Seen::Open).await;
        other.close().await.unwrap();
        lab.sees(Seen::Close).await;
    })
    .await
    .unwrap();
}

#[tokio::test]
async fn colored_display_never_answers_remote_clipboard_links_or_terminal_queries() {
    timeout(Duration::from_secs(8), async {
        let mut lab = Lab::fixture(false, false, false, true).await;
        let opening = lab.request().await;
        let terminal = lab.allow(opening).await;
        banner(&terminal).await;
        let frame = terminal.clone().next_display().await.unwrap().unwrap();
        assert_eq!(frame.text, "red!\r\n");
        assert_eq!(frame.colors.len(), 1);
        let span = &frame.colors[0];
        assert_eq!((span.start, span.end, span.palette), (0, 3, 2));
        // This is the only client input, ordered after all peer controls.
        terminal.clone().press(TerminalKey::Enter).await.unwrap();
        lab.sees(Seen::Input(vec![b'\r'])).await;
        assert!(
            timeout(Duration::from_millis(100), lab.seen.recv())
                .await
                .is_err()
        );
        terminal.disconnect();
        lab.sees(Seen::Close).await;
    })
    .await
    .unwrap();
}

#[tokio::test]
async fn three_explicit_pty_leases_have_distinct_input_and_release_only_the_closed_slot() {
    timeout(Duration::from_secs(12), async {
        let mut lab = Lab::configured(false, false, true).await;
        let pending = lab.request().await;
        let first = lab.allow(pending).await;
        banner(&first).await;

        let second = lab.connection.clone().open_terminal().await.unwrap();
        lab.sees(Seen::Open).await;
        lab.sees(Seen::Pty).await;
        lab.sees(Seen::Shell).await;
        banner(&second).await;
        let third = lab.connection.clone().open_terminal().await.unwrap();
        lab.sees(Seen::Open).await;
        lab.sees(Seen::Pty).await;
        lab.sees(Seen::Shell).await;
        banner(&third).await;

        assert!(matches!(
            lab.connection.clone().open_terminal().await,
            Err(Failed)
        ));
        first.clone().send_text(b"first".to_vec()).await.unwrap();
        second.clone().send_text(b"second".to_vec()).await.unwrap();
        let Some(Seen::TaggedInput(first_id, first_bytes)) = lab.seen.recv().await else {
            panic!("missing first input")
        };
        let Some(Seen::TaggedInput(second_id, second_bytes)) = lab.seen.recv().await else {
            panic!("missing second input")
        };
        assert_ne!(first_id, second_id);
        assert_eq!(first_bytes, b"first");
        assert_eq!(second_bytes, b"second");

        second.disconnect();
        lab.sees(Seen::Close).await;
        while lab.connection.terminal_leases.load(Acquire) != 2 {
            tokio::task::yield_now().await;
        }
        assert!(matches!(
            second.press(TerminalKey::Enter).await,
            Err(Offline)
        ));
        let fourth = lab.connection.clone().open_terminal().await.unwrap();
        lab.sees(Seen::Open).await;
        lab.sees(Seen::Pty).await;
        lab.sees(Seen::Shell).await;
        banner(&fourth).await;
        assert!(matches!(
            lab.connection.clone().open_terminal().await,
            Err(Failed)
        ));

        lab.route.send_replace(Some("different".into()));
        for other in [first, third, fourth] {
            assert!(matches!(
                other.press(TerminalKey::Enter).await,
                Err(Offline)
            ));
        }
        for _ in 0..3 {
            lab.sees(Seen::Close).await;
        }
    })
    .await
    .unwrap();
}

#[tokio::test]
async fn only_named_pty_keys_send_exact_ordered_control_bytes() {
    timeout(Duration::from_secs(8), async {
        let mut lab = Lab::new(false).await;
        let opening = lab.request().await;
        let terminal = lab.allow(opening).await;
        banner(&terminal).await;

        // Text does not gain an arbitrary escape-sequence escape hatch.
        for raw in [
            b"\x1b[A".as_slice(),
            b"\t",
            b"\x1b",
            b"\x7f",
            b"\x1b[1;5D",
            b"\x1b[1;3C",
        ] {
            assert!(matches!(
                terminal.clone().send_text(raw.to_vec()).await,
                Err(Failed)
            ));
        }

        let keys: [(TerminalKey, &[u8]); 18] = [
            (TerminalKey::Enter, b"\r"),
            (TerminalKey::Erase, b"\x7f"),
            (TerminalKey::Interrupt, b"\x03"),
            (TerminalKey::Tab, b"\t"),
            (TerminalKey::Escape, b"\x1b"),
            (TerminalKey::Up, b"\x1b[A"),
            (TerminalKey::Down, b"\x1b[B"),
            (TerminalKey::Left, b"\x1b[D"),
            (TerminalKey::Left, b"\x1b[D"),
            (TerminalKey::Right, b"\x1b[C"),
            (TerminalKey::Home, b"\x1b[H"),
            (TerminalKey::End, b"\x1b[F"),
            (TerminalKey::PageUp, b"\x1b[5~"),
            (TerminalKey::PageDown, b"\x1b[6~"),
            (TerminalKey::CtrlLeft, b"\x1b[1;5D"),
            (TerminalKey::CtrlRight, b"\x1b[1;5C"),
            (TerminalKey::AltLeft, b"\x1b[1;3D"),
            (TerminalKey::AltRight, b"\x1b[1;3C"),
        ];
        for (key, expected) in keys {
            terminal.clone().press(key).await.unwrap();
            lab.sees(Seen::Input(expected.to_vec())).await;
        }

        lab.route.send_replace(Some("different".into()));
        assert!(matches!(
            terminal.press(TerminalKey::Tab).await,
            Err(Offline)
        ));
        lab.sees(Seen::Close).await;
    })
    .await
    .unwrap();
}

#[tokio::test]
async fn revoked_or_cancelled_open_never_requests_a_shell() {
    timeout(Duration::from_secs(8), async {
        for cancelled in [false, true] {
            let mut lab = Lab::new(false).await;
            let opening = lab.request().await;
            if cancelled {
                opening.abort();
                assert!(matches!(opening.await, Err(error) if error.is_cancelled()));
            } else {
                lab.route.send_replace(Some("different".into()));
                assert!(matches!(opening.await.unwrap(), Err(Offline)));
            }
            lab.pty.take().unwrap().send(true).unwrap();
            lab.sees(Seen::Close).await;
        }
    })
    .await
    .unwrap();
}

#[tokio::test]
async fn denied_pty_or_shell_is_not_an_exec_fallback() {
    timeout(Duration::from_secs(8), async {
        for deny_shell in [false, true] {
            let mut lab = Lab::new(false).await;
            let opening = lab.request().await;
            lab.pty.take().unwrap().send(deny_shell).unwrap();
            if deny_shell {
                lab.sees(Seen::Shell).await;
                lab.shell.take().unwrap().send(false).unwrap();
            }
            assert!(matches!(opening.await.unwrap(), Err(Permission)));
            lab.sees(Seen::Close).await;
        }
    })
    .await
    .unwrap();
}

#[tokio::test]
async fn exact_lease_revision_retires_an_adopted_terminal() {
    timeout(Duration::from_secs(8), async {
        let mut lab = Lab::new(false).await;
        let opening = lab.request().await;
        let terminal = lab.allow(opening).await;
        banner(&terminal).await;
        let waiting = tokio::spawn(terminal.clone().next_output());
        // A vault update can revoke the previous revision even for the same name.
        lab.route.send_replace(Some("fixture".into()));
        assert!(matches!(waiting.await.unwrap(), Err(Offline)));
        assert!(matches!(
            terminal.press(TerminalKey::Interrupt).await,
            Err(Offline)
        ));
        lab.sees(Seen::Close).await;
    })
    .await
    .unwrap();
}

#[tokio::test]
async fn peer_eof_drains_ordinary_output_and_rejects_more_input() {
    timeout(Duration::from_secs(8), async {
        let mut lab = Lab::new(true).await;
        let opening = lab.request().await;
        let terminal = lab.allow(opening).await;
        banner(&terminal).await;
        assert_eq!(terminal.clone().next_output().await.unwrap(), None);
        assert!(matches!(
            terminal.press(TerminalKey::Enter).await,
            Err(Offline)
        ));
        assert!(lab.connection.connected());
    })
    .await
    .unwrap();
}

async fn buffered_burst(lab: &mut Lab) -> Arc<SshTerminal> {
    let opening = lab.request().await;
    let terminal = lab.allow(opening).await;
    // Don't start the consumer until the actual PTY has filled its eight slots.
    while !terminal.output.full() {
        tokio::time::sleep(Duration::from_millis(1)).await;
    }
    terminal
}

#[tokio::test]
async fn buffered_36_kib_burst_drains_exactly_and_does_not_block_input() {
    timeout(Duration::from_secs(8), async {
        let mut lab = Lab::with_burst(false, true).await;
        let terminal = buffered_burst(&mut lab).await;
        terminal.clone().press(TerminalKey::Enter).await.unwrap();
        lab.sees(Seen::Input(vec![b'\r'])).await;

        let length = "Café\n".len() + BURST_COUNT * CHUNK;
        let mut text = String::new();
        while text.len() < length {
            text.push_str(&terminal.clone().next_output().await.unwrap().unwrap());
        }
        assert_eq!(text.len(), length);
        assert!(
            text.strip_prefix("Café\n")
                .unwrap()
                .as_bytes()
                .as_chunks::<CHUNK>()
                .0
                .iter()
                .all(|chunk| chunk == &BURST)
        );
        terminal.disconnect();
        lab.sees(Seen::Close).await;
        assert!(lab.connection.connected());
    })
    .await
    .unwrap();
}

#[tokio::test]
async fn stalled_display_closes_and_revocation_interrupts_the_wait() {
    for revoke in [false, true] {
        timeout(Duration::from_secs(8), async {
            let mut lab = Lab::with_burst(false, true).await;
            let terminal = buffered_burst(&mut lab).await;
            if revoke {
                lab.route.send_replace(Some("fixture".into()));
                timeout(Duration::from_millis(1500), lab.sees(Seen::Close))
                    .await
                    .unwrap();
                assert!(matches!(terminal.next_output().await, Err(Offline)));
            } else {
                lab.sees(Seen::Close).await;
                assert!(matches!(terminal.next_output().await, Err(Failed)));
                assert!(lab.connection.connected());
            }
        })
        .await
        .unwrap();
    }
}
