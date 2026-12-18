//! Tests the production sudo probe against a pinned in-memory SSH peer.
//! No executable, socket, Docker daemon or real credential is involved.
use super::*;
use bytes::Bytes;
use russh::{Channel, ChannelId, server::ChannelOpenHandle};

const DENIAL: &[u8] = b"dial unix /var/run/docker.sock: connect: permission denied\n";
const VERSION: &[u8] = b"{\"Version\":\"fixture-version\"}\n";
const INPUT: &[u8] = b"fixture-separate-sudo\n";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Scenario {
    Direct,
    Passwordless,
    Prompt,
    WrongStream,
    Revoked,
}

struct SudoPeer {
    scenario: Scenario,
    route: watch::Sender<Option<String>>,
    observed: Arc<Mutex<Vec<u8>>>,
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
        let command = std::str::from_utf8(command).unwrap();
        assert!(command.contains("--host unix:///var/run/docker.sock version --format "));
        assert!(!command.contains("fixture-separate-sudo"));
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
            assert_eq!(self.observed.lock().unwrap().as_slice(), INPUT);
            session.data(channel, Bytes::from_static(VERSION))?;
            session.exit_status_request(channel, 0)?;
        }
        session.eof(channel)?;
        session.close(channel)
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
        let mut seed = Zeroizing::new([0; 32]);
        getrandom::fill(&mut *seed).unwrap();
        let key = PrivateKey::new(Ed25519Keypair::from_seed(&seed).into(), "").unwrap();
        let pin = key.public_key().fingerprint(HashAlg::Sha256).to_string();
        let verifier = Verify::require_pin(true, Some(pin)).unwrap();
        let (route, active) = watch::channel(Some("fixture".into()));
        let observed = Arc::new(Mutex::new(Vec::new()));
        let fixture = SudoPeer {
            scenario,
            route,
            observed: observed.clone(),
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
        let mut handle = client.unwrap();
        assert!(handle.authenticate_none(USER).await.unwrap().success());
        let session = Arc::new(Session {
            handle,
            latency_ms: 0,
            route: "fixture".into(),
            workspace: "fixture".into(),
            active,
            retired: watch::channel(false).0,
            terminal_leases: Default::default(),
        });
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
        let _ = tokio::time::timeout(Duration::from_secs(5), peer.unwrap()).await;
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
