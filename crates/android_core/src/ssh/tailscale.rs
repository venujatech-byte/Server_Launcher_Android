//! Tailscale SSH authenticates the tailnet node, not a saved SSH identity.
//! Only the explicitly selected, host-key-verified attempt can emit one check.
use super::*;
use std::{
    net::{IpAddr, SocketAddr},
    sync::atomic::{AtomicBool, Ordering},
};
use tokio::sync::oneshot;
use zeroize::Zeroizing;

#[uniffi::export(callback_interface)]
pub trait TailscaleCheck: Send + Sync {
    fn require_login(&self, token: String);
}

type Token = Zeroizing<String>;

const MAX_DEVICE_ENDPOINTS: usize = 4;

// Resolve once. Only eligible device addresses from this answer can be dialed.
// CGNAT membership is not an identity check: Verify still requires the pin.
pub(super) async fn resolve(address: &str) -> Result<Vec<SocketAddr>, RemoteError> {
    let resolved = tokio::net::lookup_host((address, 22))
        .await
        .map_err(|_| Offline)?;
    let endpoints = device_endpoints(resolved);
    (!endpoints.is_empty()).then_some(endpoints).ok_or(Offline)
}

fn device_endpoints(addrs: impl IntoIterator<Item = SocketAddr>) -> Vec<SocketAddr> {
    let mut endpoints = Vec::new();
    for endpoint in addrs {
        if endpoint.port() == 22 && device(endpoint.ip()) && !endpoints.contains(&endpoint) {
            endpoints.push(endpoint);
            if endpoints.len() == MAX_DEVICE_ENDPOINTS {
                break;
            }
        }
    }
    endpoints
}

fn device(ip: IpAddr) -> bool {
    // Exclude internal, diagnostic and 4via6 subnet-router addresses.
    match ip {
        IpAddr::V4(ip) => match ip.octets() {
            [100, 100, 0 | 100, _] | [100, 115, 92 | 93, _] | [100, 101, 102, 103] => false,
            [100, 64..=127, _, _] => true,
            _ => false,
        },
        IpAddr::V6(ip) => match ip.segments() {
            [0xfd7a, 0x115c, 0xa1e0, 0x0b1a, ..] | [0xfd7a, 0x115c, 0xa1e0, 0, 0, 0, 0, 0x53] => {
                false
            }
            [0xfd7a, 0x115c, 0xa1e0, ..] => true,
            _ => false,
        },
    }
}

const CHECK: &str = "Tailscale SSH requires an additional check.";
const PROMPT: &str = "To authenticate, visit: https://login.tailscale.com/a/";

fn login_token<'a>(waiting: &mut bool, banner: &'a str) -> Option<&'a str> {
    if banner.len() > 512 {
        *waiting = false;
        return None;
    }
    let mut lines = banner
        .lines()
        .map(|line| line.trim_matches([' ', '\t']))
        .filter(|line| !line.is_empty())
        .map(|line| {
            line.strip_prefix('#')
                .unwrap_or(line)
                .trim_start_matches([' ', '\t'])
        });
    let first = lines.next()?;
    let had_marker = std::mem::take(waiting);
    let line = match (had_marker, first, lines.next()) {
        (true, first, None) => first,
        (_, CHECK, Some(prompt)) if lines.next().is_none() => prompt,
        (false, CHECK, None) => {
            *waiting = true;
            return None;
        }
        _ => return None,
    };
    let token = line.strip_prefix(PROMPT)?;
    ((10..=64).contains(&token.len())
        && token
            .bytes()
            .all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f')))
    .then_some(token)
}

pub(super) struct Banners {
    armed: Arc<AtomicBool>,
    waiting: bool,
    send: Option<oneshot::Sender<Token>>,
}

impl Banners {
    pub(super) fn receive(&mut self, text: &str) {
        if self.armed.load(Ordering::Acquire)
            && self.send.is_some()
            && let Some(token) = login_token(&mut self.waiting, text)
            && let Some(send) = self.send.take()
        {
            let _ = send.send(Zeroizing::new(token.to_owned()));
        }
    }
}

pub(super) struct Attempt {
    armed: Arc<AtomicBool>,
    notice: oneshot::Receiver<Token>,
}

pub(super) fn check() -> (Banners, Attempt) {
    let (send, notice) = oneshot::channel();
    let armed = Arc::new(AtomicBool::new(false));
    (
        Banners {
            armed: armed.clone(),
            waiting: false,
            send: Some(send),
        },
        Attempt { armed, notice },
    )
}

impl Drop for Attempt {
    fn drop(&mut self) {
        self.armed.store(false, Ordering::Release);
    }
}

#[cfg(test)]
impl Attempt {
    pub(super) async fn wire_token(
        mut self,
        result: impl Future<Output = Result<client::AuthResult, russh::Error>>,
    ) -> (client::AuthResult, Option<Token>) {
        self.armed.store(true, Ordering::Release);
        let result = result.await.unwrap();
        (result, self.notice.try_recv().ok())
    }
}

// Keep the callback in the cancellable login future, not the SSH task. A
// delayed banner can never be delivered to a later login or completed session.
pub(super) async fn wait(
    result: impl Future<Output = Result<client::AuthResult, russh::Error>>,
    mut attempt: Attempt,
    challenge: Box<dyn TailscaleCheck>,
    active: &store::RouteLease,
    id: &str,
) -> Result<client::AuthResult, RemoteError> {
    // The caller has verified the host key and active workspace. Arm immediately
    // before polling the explicit NONE request; Drop disarms on every exit.
    if !store::active(active, id) {
        return Err(Trust);
    }
    attempt.armed.store(true, Ordering::Release);
    tokio::pin!(result);
    let reply = tokio::select! {
        biased;
        done = &mut result => done,
        Ok(mut token) = &mut attempt.notice => {
            if !store::active(active, id) {
                return Err(Trust);
            }
            challenge.require_login(std::mem::take(&mut *token));
            result.await
        }
    };
    reply.map_err(|_| Offline)
}

#[cfg(test)]
mod tests;
