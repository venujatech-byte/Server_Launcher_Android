use crate::{
    RUNTIME,
    store::{self, HostConfig, VaultError},
};
use russh::{
    client,
    keys::{HashAlg, PublicKeyOrCertificate},
};
use std::{
    sync::{Arc, OnceLock},
    time::{Duration, Instant},
};

#[derive(Clone, uniffi::Record)]
pub struct HostKey {
    pub fingerprint: String,
    pub algorithm: String,
    pub previous: Option<String>,
    pub latency_ms: u64,
}

#[derive(uniffi::Object)]
pub struct Inspection {
    host: HostConfig,
    key: HostKey,
    at: Instant,
}

#[uniffi::export]
impl Inspection {
    pub fn key_info(&self) -> HostKey {
        self.key.clone()
    }

    pub fn trust_and_save(&self, replace: bool) -> Result<(), VaultError> {
        if self.at.elapsed() > Duration::from_secs(300) {
            return Err(VaultError::Invalid);
        }
        store::trust(
            self.host.clone(),
            self.key.previous.as_deref(),
            &self.key.fingerprint,
            replace,
        )
    }
}

struct Review(Arc<OnceLock<(String, String)>>);

impl client::Handler for Review {
    type Error = russh::Error;
    async fn check_server_key(
        &mut self,
        key: &PublicKeyOrCertificate,
    ) -> Result<bool, Self::Error> {
        if let PublicKeyOrCertificate::PublicKey { key, .. } = key {
            let _ = self.0.set((
                key.fingerprint(HashAlg::Sha256).to_string(),
                key.algorithm().to_string(),
            ));
        }
        Ok(false) // A review handshake never authenticates or executes commands.
    }
}

#[uniffi::export]
pub async fn inspect_host(host: HostConfig) -> Result<Option<Arc<Inspection>>, VaultError> {
    host.validate()?;
    RUNTIME
        .spawn(async move {
            let previous = store::saved_key(&host)?;
            let seen = Arc::new(OnceLock::new());
            let at = Instant::now();
            let connect = client::connect(
                Arc::default(),
                (host.address.as_str(), host.port),
                Review(seen.clone()),
            );
            if !matches!(
                tokio::time::timeout(Duration::from_secs(5), connect).await,
                Ok(Err(russh::Error::UnknownKey))
            ) {
                return Ok(None);
            }
            Ok(seen.get().map(|(fingerprint, algorithm)| {
                Arc::new(Inspection {
                    host,
                    at,
                    key: HostKey {
                        fingerprint: fingerprint.clone(),
                        algorithm: algorithm.clone(),
                        previous,
                        latency_ms: at.elapsed().as_millis() as u64,
                    },
                })
            }))
        })
        .await
        .map_err(|_| VaultError::Locked)?
}
