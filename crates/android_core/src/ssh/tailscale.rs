//! Tailscale SSH authenticates the tailnet node, not a saved SSH identity.
//! Only the explicitly selected, host-key-verified attempt can emit one check.
use super::*;
use std::net::{IpAddr, SocketAddr};
use tokio::sync::oneshot;
use zeroize::Zeroizing;

#[uniffi::export(callback_interface)]
pub trait TailscaleCheck: Send + Sync {
    fn require_login(&self, token: String);
}

pub(super) type Token = Zeroizing<String>;

// MagicDNS is allowed. Resolve once and connect to the very same address.
// CGNAT membership is not an identity check: Verify still requires the pin.
pub(super) async fn resolve(address: &str) -> Result<SocketAddr, RemoteError> {
    tokio::net::lookup_host((address, 22))
        .await
        .map_err(|_| Offline)?
        .find(|endpoint| device(endpoint.ip()))
        .ok_or(Offline)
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

fn login_token(banner: &str) -> Option<&str> {
    if banner.len() > 512 {
        return None;
    }
    let mut lines = banner.lines().filter(|line| !line.is_empty());
    if lines.next()? != "# Tailscale SSH requires an additional check." {
        return None;
    }
    let token = lines
        .next()?
        .strip_prefix("# To authenticate, visit: https://login.tailscale.com/a/")?;
    (lines.next().is_none()
        && (10..=64).contains(&token.len())
        && token
            .bytes()
            .all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f')))
    .then_some(token)
}

impl Verify {
    pub(super) fn banner(&mut self, text: &str) {
        if self.notice.is_some()
            && let Some(token) = login_token(text)
            && let Some(sender) = self.notice.take()
        {
            let _ = sender.send(Zeroizing::new(token.to_owned()));
        }
    }
}

// Keep the callback in the cancellable login future, not the SSH task. A
// delayed banner can never be delivered to a later login or completed session.
pub(super) async fn wait(
    result: impl Future<Output = Result<client::AuthResult, russh::Error>>,
    notice: oneshot::Receiver<Token>,
    challenge: Box<dyn TailscaleCheck>,
    active: &store::RouteLease,
    id: &str,
) -> Result<client::AuthResult, RemoteError> {
    tokio::pin!(result);
    let reply = tokio::select! {
        biased;
        done = &mut result => done,
        Ok(mut token) = notice => {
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
