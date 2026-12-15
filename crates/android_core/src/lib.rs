mod store;
use russh::{
    client,
    keys::{HashAlg, PublicKey, PublicKeyOrCertificate},
};
use std::{
    sync::{Arc, LazyLock, OnceLock},
    time::Duration,
};
use tokio::runtime::{Builder, Runtime};

uniffi::setup_scaffolding!();

static RUNTIME: LazyLock<Runtime> = LazyLock::new(|| {
    Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .build()
        .unwrap()
});

#[uniffi::export]
pub async fn fingerprint(public_key: String) -> Option<String> {
    RUNTIME
        .spawn(async move {
            let key = PublicKey::from_openssh(&public_key).ok()?;
            Some(key.fingerprint(HashAlg::Sha256).to_string())
        })
        .await
        .ok()
        .flatten()
}

struct Review(Arc<OnceLock<String>>);

impl client::Handler for Review {
    type Error = russh::Error;

    async fn check_server_key(
        &mut self,
        key: &PublicKeyOrCertificate,
    ) -> Result<bool, Self::Error> {
        let _ = self
            .0
            .set(key.public_key().fingerprint(HashAlg::Sha256).to_string());
        Ok(false) // First contact only. Never authenticate before explicit trust.
    }
}

#[uniffi::export]
pub async fn review_host(host: String, port: u16) -> Option<String> {
    if port == 0 || host.is_empty() || host.len() > 253 || host.contains(char::is_whitespace) {
        return None;
    }
    RUNTIME
        .spawn(async move {
            let seen = Arc::new(OnceLock::new());
            let connect = client::connect(Arc::default(), (host, port), Review(seen.clone()));
            let _ = tokio::time::timeout(Duration::from_secs(5), connect).await;
            seen.get().cloned()
        })
        .await
        .ok()
        .flatten()
}
