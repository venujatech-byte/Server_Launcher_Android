//! Tests the production sudo probe against a pinned in-memory SSH peer.
//! No executable, socket, Docker daemon or real credential is involved.
use super::*;
use crate::store::sudo_credential::Fixture;
use bytes::Bytes;
use russh::{Channel, ChannelId, server::ChannelOpenHandle};
use std::sync::atomic::{AtomicUsize, Ordering};

const DENIAL: &[u8] = b"dial unix /var/run/docker.sock: connect: permission denied\n";
const VERSION: &[u8] = b"{\"Version\":\"fixture-version\"}\n";
const INPUT: &[u8] = b"fixture-separate-sudo\n";
const FRESH: &[u8] = b"fixture-current-sudo\n";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Scenario {
    Direct,
    Passwordless,
    Prompt,
    WrongStream,
    Revoked,
}

#[derive(Debug)]
enum SlotChange {
    Replace,
    Forget,
    ForgetAndSave,
}

struct SudoPeer {
    scenario: Scenario,
    route: watch::Sender<Option<String>>,
    observed: Arc<Mutex<Vec<u8>>>,
    execs: Arc<AtomicUsize>,
    held: Option<(oneshot::Sender<()>, oneshot::Receiver<()>)>,
    expected: &'static [u8],
    direct: Option<ChannelId>,
    sudo: Option<ChannelId>,
}

impl server::Handler for SudoPeer {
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
        reply.accept().await;
        Ok(())
    }

    async fn exec_request(
        &mut self,
        channel: ChannelId,
        command: &[u8],
        session: &mut server::Session,
    ) -> Result<(), Self::Error> {
        self.execs.fetch_add(1, Ordering::AcqRel);
        let command = std::str::from_utf8(command).unwrap();
        assert!(command.contains("--host unix:///var/run/docker.sock version --format "));
        assert!(!command.contains("fixture-separate-sudo"));
        assert!(!command.contains("fixture-current-sudo"));
        session.channel_success(channel)?;
        if let Some((_, tail)) = command.split_once("sudo -k -S -p '") {
            assert!(self.direct.is_some() && self.sudo.replace(channel).is_none());
            let token = tail.split_once("' -- docker").unwrap().0;
            assert!(token.starts_with("LauncherSudo-") && token.ends_with(':'));
            match self.scenario {
                Scenario::Direct => panic!("a direct result must not start sudo"),
                Scenario::Passwordless => {
                    session.data(channel, Bytes::from_static(VERSION))?;
                    session.exit_status_request(channel, 0)?;
                    session.eof(channel)?;
                    session.close(channel)?;
                }
                Scenario::WrongStream => {
                    session.data(channel, token.to_owned().into_bytes())?;
                    session.extended_data(channel, 1, token.to_owned().into_bytes())?;
                }
                Scenario::Revoked => {
                    self.route.send_replace(None);
                    session.extended_data(channel, 1, token.to_owned().into_bytes())?;
                }
                Scenario::Prompt => {
                    if let Some((reached, release)) = self.held.take() {
                        reached.send(()).unwrap();
                        if release.await.is_err() {
                            return Ok(());
                        }
                    }
                    session.extended_data(channel, 1, token.as_bytes()[..10].to_vec())?;
                    session.extended_data(channel, 1, token.as_bytes()[10..].to_vec())?;
                }
            }
        } else {
            assert!(self.direct.replace(channel).is_none());
        }
        Ok(())
    }

    async fn data(
        &mut self,
        channel: ChannelId,
        data: &[u8],
        _: &mut server::Session,
    ) -> Result<(), Self::Error> {
        assert_eq!(Some(channel), self.sudo);
        assert_eq!(self.scenario, Scenario::Prompt);
        self.observed.lock().unwrap().extend_from_slice(data);
        Ok(())
    }

    async fn channel_eof(
        &mut self,
        channel: ChannelId,
        session: &mut server::Session,
    ) -> Result<(), Self::Error> {
        if Some(channel) == self.direct {
            if self.scenario == Scenario::Direct {
                session.data(channel, Bytes::from_static(VERSION))?;
                session.exit_status_request(channel, 0)?;
            } else {
                session.extended_data(channel, 1, Bytes::from_static(DENIAL))?;
                session.exit_status_request(channel, 1)?;
            }
        } else {
            assert_eq!(self.scenario, Scenario::Prompt);
            assert_eq!(Some(channel), self.sudo);
            assert_eq!(self.observed.lock().unwrap().as_slice(), self.expected);
            session.data(channel, Bytes::from_static(VERSION))?;
            session.exit_status_request(channel, 0)?;
        }
        session.eof(channel)?;
        session.close(channel)
    }
}

struct Wire<Close> {
    session: Arc<Session>,
    peer: Close,
    observed: Arc<Mutex<Vec<u8>>>,
    execs: Arc<AtomicUsize>,
    host: HostConfig,
    pin: String,
}

async fn launch(
    scenario: Scenario,
    held: Option<(oneshot::Sender<()>, oneshot::Receiver<()>)>,
    expected: &'static [u8],
) -> Wire<impl Future<Output = ()>> {
    let mut seed = Zeroizing::new([0; 32]);
    getrandom::fill(&mut *seed).unwrap();
    let key = PrivateKey::new(Ed25519Keypair::from_seed(&seed).into(), "").unwrap();
    let pin = key.public_key().fingerprint(HashAlg::Sha256).to_string();
    let verifier = Verify::require_pin(true, Some(pin.clone())).unwrap();
    let host = HostConfig {
        id: "sudo-fixture".into(),
        name: "Fixture".into(),
        address: "docker.test.invalid".into(),
        port: 22,
        user: USER.into(),
        directory: String::new(),
        strict: true,
        unlock: false,
        keepalive: 30,
        password_auth: false,
    };
    let (route, active) = watch::channel(Some(host.id.clone()));
    let observed = Arc::new(Mutex::new(Vec::new()));
    let execs = Arc::new(AtomicUsize::new(0));
    let fixture = SudoPeer {
        scenario,
        route,
        observed: observed.clone(),
        execs: execs.clone(),
        held,
        expected,
        direct: None,
        sudo: None,
    };
    let config = server::Config {
        keys: vec![key],
        ..Default::default()
    };
    let (left, right) = tokio::io::duplex(32 * 1024);
    let (peer, client) = tokio::join!(
        server::run_stream(Arc::new(config), left, fixture),
        client::connect_stream(Arc::default(), right, verifier),
    );
    let peer = peer.unwrap();
    let mut handle = client.unwrap();
    assert!(handle.authenticate_none(USER).await.unwrap().success());
    let session = Arc::new(Session {
        handle,
        latency_ms: 0,
        route: format!("{}@[{}]:{}\n{pin}", host.user, host.address, host.port),
        workspace: host.id.clone(),
        active,
        retired: watch::channel(false).0,
        terminal_leases: Default::default(),
    });
    Wire {
        session,
        peer: async move {
            let _ = peer.await;
        },
        observed,
        execs,
        host,
        pin,
    }
}

#[tokio::test]
async fn docker_sudo_probe_transmits_only_once_for_a_pinned_stderr_challenge() {
    for (scenario, result) in [
        (Scenario::Direct, "Direct"),
        (Scenario::Passwordless, "WithoutPassword"),
        (Scenario::Prompt, "WithPassword"),
        (Scenario::WrongStream, "rejected"),
        (Scenario::Revoked, "rejected"),
    ] {
        let Wire {
            session,
            peer,
            observed,
            ..
        } = launch(scenario, None, INPUT).await;
        let outcome = tokio::time::timeout(
            Duration::from_secs(5),
            session
                .clone()
                .test_docker_sudo_password(Some(INPUT[..INPUT.len() - 1].to_vec())),
        )
        .await
        .unwrap();
        match outcome {
            Ok(actual) => assert_eq!(format!("{actual:?}"), result),
            Err(Permission | Trust | Offline) => assert_eq!(result, "rejected"),
            Err(other) => panic!("unexpected fixture result: {other:?}"),
        }
        drop(session);
        let _ = tokio::time::timeout(Duration::from_secs(5), peer).await;
        assert_eq!(
            observed.lock().unwrap().as_slice(),
            if scenario == Scenario::Prompt {
                INPUT
            } else {
                b""
            }
        );
    }
}

#[tokio::test]
async fn saved_review_rejects_replacement_forget_and_reenroll_before_a_held_nonce() {
    for change in [
        SlotChange::Replace,
        SlotChange::Forget,
        SlotChange::ForgetAndSave,
    ] {
        let (reached, awaiting_nonce) = oneshot::channel();
        let (release, held) = oneshot::channel();
        let Wire {
            session,
            peer,
            observed,
            execs,
            host,
            pin,
        } = launch(Scenario::Prompt, Some((reached, held)), INPUT).await;
        let slot = Fixture::new(host, pin);
        slot.set(Some("fixture-separate-sudo"), false);
        let approval = session.prepare_saved_docker_sudo_fixture(&slot).unwrap();
        let running = tokio::spawn(approval.clone().run());
        tokio::time::timeout(Duration::from_secs(5), awaiting_nonce)
            .await
            .unwrap()
            .unwrap();
        assert!(observed.lock().unwrap().is_empty());
        assert_eq!(execs.load(Ordering::Acquire), 2);
        assert_eq!(slot.lookups.load(Ordering::Acquire), 0);

        match change {
            SlotChange::Replace => slot.set(Some("fixture-current-sudo"), true),
            SlotChange::Forget => slot.set(None, true),
            SlotChange::ForgetAndSave => {
                slot.set(None, true);
                slot.set(Some("fixture-current-sudo"), false);
            }
        }
        assert!(release.send(()).is_ok());
        let ended = tokio::time::timeout(Duration::from_secs(5), running)
            .await
            .unwrap()
            .unwrap();
        assert!(matches!(ended, Err(Trust)), "{change:?}: {ended:?}");
        assert_eq!(slot.lookups.load(Ordering::Acquire), 0, "{change:?}");
        assert!(matches!(approval.run().await, Err(Trust)));
        assert!(session.connected()); // Do not retire unrelated SSH work on this lease.
        assert_eq!(execs.load(Ordering::Acquire), 2);
        drop(session);
        let _ = tokio::time::timeout(Duration::from_secs(5), peer).await;
        assert!(observed.lock().unwrap().is_empty());
    }
}

#[tokio::test]
async fn only_a_fresh_saved_review_can_send_the_current_slot_once() {
    let Wire {
        session,
        peer,
        observed,
        execs,
        host,
        pin,
    } = launch(Scenario::Prompt, None, FRESH).await;
    let slot = Fixture::new(host, pin);
    slot.set(Some("fixture-separate-sudo"), false);
    let stale = session.prepare_saved_docker_sudo_fixture(&slot).unwrap();
    slot.set(None, true);
    assert!(session.prepare_saved_docker_sudo_fixture(&slot).is_none());
    slot.set(Some("fixture-current-sudo"), false);
    assert!(matches!(
        session.clone().test_docker_sudo_password(None).await,
        Err(Permission)
    ));
    assert!(matches!(stale.run().await, Err(Trust)));
    assert_eq!(execs.load(Ordering::Acquire), 0);

    let current = session.prepare_saved_docker_sudo_fixture(&slot).unwrap();
    assert_eq!(slot.lookups.load(Ordering::Acquire), 0);
    let success = tokio::time::timeout(Duration::from_secs(5), current.clone().run())
        .await
        .unwrap();
    assert_eq!(format!("{:?}", success.unwrap()), "WithPassword");
    assert_eq!(slot.lookups.load(Ordering::Acquire), 1);
    assert!(matches!(current.run().await, Err(Trust)));
    assert_eq!(execs.load(Ordering::Acquire), 2);
    drop(session);
    let _ = tokio::time::timeout(Duration::from_secs(5), peer).await;
    assert_eq!(observed.lock().unwrap().as_slice(), FRESH);
}
