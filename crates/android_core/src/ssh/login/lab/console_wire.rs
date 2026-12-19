//! A pinned in-memory peer; it never starts a shell or touches a live host.
use super::*;
use crate::tasks::console::{ConsoleCommandProgress, ConsoleInterpreter, PreparedConsoleCommand};
use bytes::Bytes;
use russh::{Channel, ChannelId, server::ChannelOpenHandle};
use tokio::sync::mpsc;

const SCRIPT: &str = "printf 'reviewed shell\n'\n";
const PYTHON: &str = "print('reviewed Python')\n";
const OUT: &str = "pending stdout\n";
const ERR: &str = "pending stderr\n";
const LAST: &str = "last stdout\n";
const UNASSIGNED_KIND: u32 = 42;
const UNASSIGNED_DATA: &str = "unassigned SSH stream data\n";

#[derive(Debug, PartialEq, Eq)]
enum Seen {
    Open,
    Exec(Vec<u8>),
    StdinEof(ChannelId, Vec<u8>),
}

struct ConsolePeer {
    seen: mpsc::UnboundedSender<Seen>,
    source: Vec<u8>,
}

impl server::Handler for ConsolePeer {
    type Error = russh::Error;

    async fn auth_none(&mut self, user: &str) -> Result<Auth, Self::Error> {
        assert_eq!(user, USER);
        Ok(Auth::Accept)
    }

    async fn channel_open_session(
        &mut self,
        _: Channel<server::Msg>,
        reply: ChannelOpenHandle,
        _: &mut server::Session,
    ) -> Result<(), Self::Error> {
        self.seen.send(Seen::Open).unwrap();
        reply.accept().await;
        Ok(())
    }

    async fn exec_request(
        &mut self,
        channel: ChannelId,
        command: &[u8],
        session: &mut server::Session,
    ) -> Result<(), Self::Error> {
        self.seen.send(Seen::Exec(command.to_vec())).unwrap();
        session.channel_success(channel)
    }

    async fn data(
        &mut self,
        _: ChannelId,
        data: &[u8],
        _: &mut server::Session,
    ) -> Result<(), Self::Error> {
        self.source.extend_from_slice(data);
        assert!(self.source.len() <= SCRIPT.len().max(PYTHON.len()));
        Ok(())
    }

    async fn channel_eof(
        &mut self,
        channel: ChannelId,
        session: &mut server::Session,
    ) -> Result<(), Self::Error> {
        self.seen
            .send(Seen::StdinEof(channel, std::mem::take(&mut self.source)))
            .unwrap();
        session.extended_data(
            channel,
            UNASSIGNED_KIND,
            Bytes::from_static(UNASSIGNED_DATA.as_bytes()),
        )?;
        session.data(channel, Bytes::from_static(OUT.as_bytes()))?;
        session.extended_data(channel, 1, Bytes::from_static(ERR.as_bytes()))
    }

    async fn pty_request(
        &mut self,
        _: ChannelId,
        _: &str,
        _: u32,
        _: u32,
        _: u32,
        _: u32,
        _: &[(russh::Pty, u32)],
        _: &mut server::Session,
    ) -> Result<(), Self::Error> {
        panic!("a reviewed Console command must not request a PTY")
    }

    async fn shell_request(
        &mut self,
        _: ChannelId,
        _: &mut server::Session,
    ) -> Result<(), Self::Error> {
        panic!("a reviewed Console command must not open a shell")
    }
}

struct Wire {
    session: Arc<Session>,
    _route: watch::Sender<Option<String>>,
    seen: mpsc::UnboundedReceiver<Seen>,
    peer: server::RunningSession<ConsolePeer>,
}

impl Wire {
    async fn finish(self) {
        drop(self.session);
        let _ = self.peer.await;
    }

    async fn open() -> Self {
        let mut seed = Zeroizing::new([0; 32]);
        getrandom::fill(&mut *seed).unwrap();
        let key = PrivateKey::new(Ed25519Keypair::from_seed(&seed).into(), "").unwrap();
        let pin = key.public_key().fingerprint(HashAlg::Sha256).to_string();
        let verify = Verify::require_pin(true, Some(pin.clone())).unwrap();
        let (noticed, seen) = mpsc::unbounded_channel();
        let config = server::Config {
            keys: vec![key],
            ..Default::default()
        };
        let (left, right) = tokio::io::duplex(32 * 1024);
        let (peer, handle) = tokio::join!(
            server::run_stream(
                Arc::new(config),
                left,
                ConsolePeer {
                    seen: noticed,
                    source: Vec::new(),
                },
            ),
            client::connect_stream(Arc::default(), right, verify),
        );
        let mut handle = handle.unwrap();
        assert!(handle.authenticate_none(USER).await.unwrap().success());
        let (_route, active) = watch::channel(Some("fixture".into()));
        Self {
            session: Arc::new(Session {
                handle,
                latency_ms: 0,
                route: format!("{USER}@[fixture.invalid]:22\n{pin}"),
                workspace: "fixture".into(),
                active,
                retired: watch::channel(false).0,
                terminal_leases: Default::default(),
            }),
            _route,
            seen,
            peer: peer.unwrap(),
        }
    }
}

async fn both_streams(task: &PreparedConsoleCommand) -> ConsoleCommandProgress {
    loop {
        if let Some(frame) = task.progress(0) {
            assert!(frame.stderr.is_empty() || frame.stderr == ERR);
            if frame.stdout == OUT && frame.stderr == ERR {
                return frame;
            }
        }
        tokio::time::sleep(Duration::from_millis(5)).await;
    }
}

async fn exchange(kind: ConsoleInterpreter, source: &str, command: &str, retire: bool) {
    let mut wire = Wire::open().await;
    let approved = wire
        .session
        .clone()
        .prepare_console_command(kind, source.into(), "a'b".into())
        .unwrap();
    assert!(
        approved
            .preview()
            .ends_with(&format!("{command}\n\nstdin:\n{source}"))
    );
    assert!(approved.progress(0).is_none());
    assert!(wire.seen.try_recv().is_err());

    let running = tokio::spawn(approved.clone().run_once());
    assert_eq!(wire.seen.recv().await, Some(Seen::Open));
    assert_eq!(
        wire.seen.recv().await,
        Some(Seen::Exec(command.as_bytes().to_vec()))
    );
    let Some(Seen::StdinEof(channel, stdin)) = wire.seen.recv().await else {
        panic!("reviewed source did not end with EOF");
    };
    assert_eq!(stdin, source.as_bytes());

    let frame = both_streams(&approved).await;
    assert!(!running.is_finished());
    assert!(!frame.truncated);
    assert_eq!(frame.revision, 2); // Unassigned data did not publish a revision.
    assert!(approved.progress(frame.revision).is_none());
    assert!(approved.clone().run_once().await.is_err());
    if retire {
        approved.retire();
        assert!(approved.progress(0).is_none());
    }

    let peer = wire.peer.handle();
    peer.data(channel, Bytes::from_static(LAST.as_bytes()))
        .await
        .unwrap();
    peer.exit_status_request(channel, 7).await.unwrap();
    peer.eof(channel).await.unwrap();
    peer.close(channel).await.unwrap();
    let result = running.await.unwrap().unwrap();
    assert_eq!(result.stdout, [OUT, LAST].concat());
    assert_eq!(result.stderr, ERR);
    assert_eq!(result.exit_code, 7);
    assert!(!result.truncated);
    assert!(approved.progress(0).is_none());
    assert!(wire.seen.try_recv().is_err());
    drop(peer);
    wire.finish().await;
}

#[tokio::test]
async fn reviewed_console_streams_separate_output_before_exit_without_changing_its_input() {
    tokio::time::timeout(Duration::from_secs(8), async {
        exchange(
            ConsoleInterpreter::Shell,
            SCRIPT,
            "CDPATH= cd \"$HOME\"/'a'\\''b' && exec sh -s --",
            false,
        )
        .await;
        exchange(
            ConsoleInterpreter::Python,
            PYTHON,
            "CDPATH= cd \"$HOME\"/'a'\\''b' && exec python3 -",
            true,
        )
        .await;
    })
    .await
    .unwrap();
}

#[tokio::test]
async fn a_retired_or_stale_console_review_opens_no_channel() {
    tokio::time::timeout(Duration::from_secs(5), async {
        let mut wire = Wire::open().await;
        let prepare = || {
            wire.session
                .clone()
                .prepare_console_command(ConsoleInterpreter::Shell, SCRIPT.into(), ".".into())
                .unwrap()
        };
        let retired = prepare();
        let stale = prepare();
        retired.retire();
        assert!(retired.clone().run_once().await.is_err());
        assert!(retired.progress(0).is_none());
        wire.session.retire();
        assert!(stale.clone().run_once().await.is_err());
        assert!(stale.progress(0).is_none());
        assert!(wire.seen.try_recv().is_err());
        wire.finish().await;
    })
    .await
    .unwrap();
}

#[tokio::test]
async fn legacy_review_keeps_its_existing_extended_data_capture() {
    tokio::time::timeout(Duration::from_secs(5), async {
        let mut wire = Wire::open().await;
        let task = wire.session.clone().prepare_script(SCRIPT.into()).unwrap();
        let running = tokio::spawn(task.run());
        assert_eq!(wire.seen.recv().await, Some(Seen::Open));
        assert_eq!(
            wire.seen.recv().await,
            Some(Seen::Exec(b"exec sh -s --".to_vec()))
        );
        let Some(Seen::StdinEof(channel, stdin)) = wire.seen.recv().await else {
            panic!("reviewed source did not end with EOF");
        };
        assert_eq!(stdin, SCRIPT.as_bytes());
        let peer = wire.peer.handle();
        peer.exit_status_request(channel, 0).await.unwrap();
        peer.eof(channel).await.unwrap();
        peer.close(channel).await.unwrap();
        let result = running.await.unwrap().unwrap();
        assert_eq!(result.stdout, OUT);
        assert_eq!(result.stderr, [UNASSIGNED_DATA, ERR].concat());
        assert_eq!(result.exit_code, 0);
        assert!(!result.truncated);
        drop(peer);
        wire.finish().await;
    })
    .await
    .unwrap();
}
