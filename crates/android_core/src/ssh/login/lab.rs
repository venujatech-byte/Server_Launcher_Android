//! In-memory SSH handshakes, not an account login or a browser test. The
//! duplex stream cannot resolve a hostname, bind a listener or open a socket.
use super::*;
use russh::{
    keys::ssh_key::private::Ed25519Keypair,
    server::{self, Auth},
};
use std::sync::Mutex;
use tokio::sync::{Notify, oneshot, watch};

const USER: &str = "fixture";
const SAMPLE: &str = "  Café 東京  ";
const BANNER: &str = "# Tailscale SSH requires an additional check.\r\n# To authenticate, visit: https://login.tailscale.com/a/000000000000\r\n";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Method {
    Tailscale,
    Typed,
}

struct Peer {
    calls: Arc<Mutex<Vec<Method>>>,
    allow: bool,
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
        Ok(Some(BANNER.to_owned()))
    }

    async fn auth_none(&mut self, user: &str) -> Result<Auth, Self::Error> {
        Ok(self.answer(Method::Tailscale, user == USER))
    }

    async fn auth_password(&mut self, user: &str, password: &str) -> Result<Auth, Self::Error> {
        Ok(self.answer(Method::Typed, user == USER && password == SAMPLE))
    }
}

struct Prompt(Arc<Notify>);

impl TailscaleCheck for Prompt {
    fn require_login(&self, token: String) {
        assert!(token == "000000000000");
        self.0.notify_one();
    }
}

async fn exchange(method: Method, allow: bool, correct_pin: bool) {
    let mut seed = Zeroizing::new([0; 32]);
    getrandom::fill(&mut *seed).unwrap();
    let key = PrivateKey::new(Ed25519Keypair::from_seed(&seed).into(), "").unwrap();
    let pin = key.public_key().fingerprint(HashAlg::Sha256).to_string();
    let mut verify =
        Verify::require_pin(true, Some(if correct_pin { pin } else { "changed".into() })).unwrap();
    let (notify, notice) = oneshot::channel();
    if method == Method::Tailscale {
        verify.notice = Some(notify);
    }
    let config = server::Config {
        keys: vec![key],
        ..Default::default()
    };
    let calls = Arc::new(Mutex::new(Vec::new()));
    let peer = Peer {
        calls: calls.clone(),
        allow,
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
            Method::Tailscale => {
                let (_owner, active) = watch::channel(Some("fixture".into()));
                let checked = Arc::new(Notify::new());
                let prompt = Box::new(Prompt(checked.clone()));
                // russh batches the banner and decision. Hold completion until
                // the real banner crosses Verify and the app's one-use callback.
                let held_reply = async {
                    let reply = client.authenticate_none(USER).await?;
                    checked.notified().await;
                    Ok(reply)
                };
                tailscale::wait(held_reply, notice, prompt, &active, "fixture")
                    .await
                    .unwrap()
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
async fn verified_tailnet_banner_reaches_callback_before_grant_or_denial() {
    for allow in [true, false] {
        tokio::time::timeout(
            Duration::from_secs(8),
            exchange(Method::Tailscale, allow, true),
        )
        .await
        .unwrap();
    }
}

#[tokio::test]
async fn typed_password_preserves_bytes_and_does_not_fall_back() {
    for allow in [true, false] {
        tokio::time::timeout(Duration::from_secs(8), exchange(Method::Typed, allow, true))
            .await
            .unwrap();
    }
}

#[tokio::test]
async fn changed_key_prevents_both_authentication_methods() {
    for method in [Method::Typed, Method::Tailscale] {
        tokio::time::timeout(Duration::from_secs(8), exchange(method, true, false))
            .await
            .unwrap();
    }
}
