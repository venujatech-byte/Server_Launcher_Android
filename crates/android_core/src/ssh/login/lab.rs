//! In-memory SSH handshakes, not an account login or a browser test. The
//! duplex stream cannot resolve a hostname, bind a listener or open a socket.
use super::*;
mod console_wire;
mod sudo_wire;
use russh::{
    keys::ssh_key::private::Ed25519Keypair,
    server::{self, Auth},
};
use std::sync::Mutex;
use tokio::sync::{Notify, oneshot, watch};

const USER: &str = "fixture";
const SAMPLE: &str = "  Café 東京  ";
const CHECK_ID: &str = "Server_check-2026";
const BANNER: &str = concat!(
    "Authorized-use SSH service notice.\r\n",
    "# Tailscale SSH requires an additional check.\r\n",
    "# To authenticate, visit:\t https://login.tailscale.com/a/Server_check-2026\r\n",
    "Approval returns to this session.\r\n",
);

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Method {
    Tailscale,
    Typed,
}

struct Peer {
    calls: Arc<Mutex<Vec<Method>>>,
    allow: bool,
    wire_banner: bool,
    hold: Option<(oneshot::Sender<()>, oneshot::Receiver<bool>)>,
}

impl Peer {
    fn answer(&self, method: Method, valid: bool) -> Auth {
        self.calls.lock().unwrap().push(method);
        if self.allow && valid {
            Auth::Accept
        } else {
            Auth::reject()
        }
    }
}

impl server::Handler for Peer {
    type Error = russh::Error;

    async fn authentication_banner(&mut self) -> Result<Option<String>, Self::Error> {
        Ok(self.wire_banner.then(|| BANNER.to_owned()))
    }

    async fn auth_none(&mut self, user: &str) -> Result<Auth, Self::Error> {
        if let Some((entered, approval)) = self.hold.take() {
            entered.send(()).unwrap();
            self.allow = approval.await.unwrap_or(false);
        }
        Ok(self.answer(Method::Tailscale, user == USER))
    }

    async fn auth_password(&mut self, user: &str, password: &str) -> Result<Auth, Self::Error> {
        Ok(self.answer(Method::Typed, user == USER && password == SAMPLE))
    }
}

struct Prompt(Arc<Notify>);

impl TailscaleCheck for Prompt {
    fn require_login(&self, token: String) {
        assert!(token == CHECK_ID);
        self.0.notify_one();
    }
}

async fn exchange(method: Method, allow: bool, correct_pin: bool, wire_banner: bool) {
    let mut seed = Zeroizing::new([0; 32]);
    getrandom::fill(&mut *seed).unwrap();
    let key = PrivateKey::new(Ed25519Keypair::from_seed(&seed).into(), "").unwrap();
    let pin = key.public_key().fingerprint(HashAlg::Sha256).to_string();
    let mut verify =
        Verify::require_pin(true, Some(if correct_pin { pin } else { "changed".into() })).unwrap();
    let (banners, attempt) = tailscale::check();
    if method == Method::Tailscale {
        verify.check = Some(banners);
    }
    let config = server::Config {
        keys: vec![key],
        ..Default::default()
    };
    let calls = Arc::new(Mutex::new(Vec::new()));
    let peer = Peer {
        calls: calls.clone(),
        allow,
        wire_banner,
        hold: None,
    };
    let (left, right) = tokio::io::duplex(32 * 1024);
    let (server, client) = tokio::join!(
        server::run_stream(Arc::new(config), left, peer),
        client::connect_stream(Arc::default(), right, verify)
    );
    let server = server.unwrap();
    if correct_pin {
        let mut client = client.unwrap();
        let result = match method {
            Method::Typed => {
                let mut input = typed_password(SAMPLE.as_bytes().to_vec()).unwrap();
                client
                    .authenticate_password(USER, std::mem::take(&mut *input))
                    .await
                    .unwrap()
            }
            Method::Tailscale if wire_banner => {
                // russh queues its static wire banner and auth verdict together.
                // Observe the verified Handler separately from the held fixture below.
                let (reply, token) = attempt.wire_token(client.authenticate_none(USER)).await;
                assert!(token.is_some_and(|token| token.as_str() == CHECK_ID));
                reply
            }
            Method::Tailscale => {
                let (_owner, active) = watch::channel(Some("fixture".into()));
                let callback = Arc::new(Notify::new());
                let reply = tailscale::wait(
                    client.authenticate_none(USER),
                    attempt,
                    Box::new(Prompt(callback.clone())),
                    &active,
                    "fixture",
                )
                .await
                .unwrap();
                assert!(
                    tokio::time::timeout(Duration::ZERO, callback.notified())
                        .await
                        .is_err()
                );
                reply
            }
        };
        assert_eq!(result.success(), allow);
        assert_eq!(calls.lock().unwrap().as_slice(), &[method]);
        drop(client);
    } else {
        assert!(matches!(client, Err(russh::Error::UnknownKey)));
        assert!(calls.lock().unwrap().is_empty());
    }
    // The peer can see EOF or a disconnect, including a rejected host key.
    let _ = server.await;
}

#[tokio::test]
async fn verified_wire_banner_reaches_handler_and_cached_login_needs_no_callback() {
    for allow in [true, false] {
        tokio::time::timeout(Duration::from_secs(8), async {
            exchange(Method::Tailscale, allow, true, true).await;
            exchange(Method::Tailscale, allow, true, false).await;
        })
        .await
        .unwrap();
    }
}

async fn held_tailnet(allow: bool) {
    let mut seed = Zeroizing::new([0; 32]);
    getrandom::fill(&mut *seed).unwrap();
    let key = PrivateKey::new(Ed25519Keypair::from_seed(&seed).into(), "").unwrap();
    let pin = key.public_key().fingerprint(HashAlg::Sha256).to_string();
    let verify = Verify::require_pin(true, Some(pin)).unwrap();
    let (mut banners, attempt) = tailscale::check();
    let (entered, requested) = oneshot::channel();
    let (approve, verdict) = oneshot::channel();
    let calls = Arc::new(Mutex::new(Vec::new()));
    let peer = Peer {
        calls: calls.clone(),
        allow: false,
        wire_banner: false,
        hold: Some((entered, verdict)),
    };
    let config = server::Config {
        keys: vec![key],
        ..Default::default()
    };
    let (left, right) = tokio::io::duplex(32 * 1024);
    let (server, client) = tokio::join!(
        server::run_stream(Arc::new(config), left, peer),
        client::connect_stream(Arc::default(), right, verify)
    );
    let mut client = client.unwrap();
    let (_owner, active) = watch::channel(Some("fixture".into()));
    let callback = Arc::new(Notify::new());
    let prompt = Box::new(Prompt(callback.clone()));
    let checking = tokio::spawn(async move {
        tailscale::wait(
            client.authenticate_none(USER),
            attempt,
            prompt,
            &active,
            "fixture",
        )
        .await
    });
    requested.await.unwrap();
    assert!(!checking.is_finished());

    // This peer really waits for the test's verdict inside auth_none. Its
    // public banner hook cannot flush until then; feed complete messages at
    // the same parser used by Verify. The earlier test covers the wire hook.
    banners.receive(" \t# Tailscale SSH requires an additional check. \r\n");
    banners.receive("To authenticate, visit: https://login.tailscale.com/a/Server_check-2026 \n");
    callback.notified().await;
    assert!(!checking.is_finished());
    banners.receive(BANNER);
    approve.send(allow).unwrap();
    assert_eq!(checking.await.unwrap().unwrap().success(), allow);
    assert!(
        tokio::time::timeout(Duration::ZERO, callback.notified())
            .await
            .is_err()
    );
    assert_eq!(calls.lock().unwrap().as_slice(), &[Method::Tailscale]);
    let _ = server.unwrap().await;
}

#[tokio::test]
async fn approval_is_delivered_once_while_real_none_login_waits() {
    tokio::time::timeout(Duration::from_secs(8), async {
        held_tailnet(true).await;
        held_tailnet(false).await;
    })
    .await
    .unwrap();
}

#[tokio::test]
async fn typed_password_preserves_bytes_and_does_not_fall_back() {
    for allow in [true, false] {
        tokio::time::timeout(
            Duration::from_secs(8),
            exchange(Method::Typed, allow, true, true),
        )
        .await
        .unwrap();
    }
}

#[tokio::test]
async fn changed_key_prevents_both_authentication_methods() {
    for method in [Method::Typed, Method::Tailscale] {
        tokio::time::timeout(Duration::from_secs(8), exchange(method, true, false, true))
            .await
            .unwrap();
    }
}
