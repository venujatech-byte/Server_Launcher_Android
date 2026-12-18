mod channel;
mod desktop;
mod devices;
mod files;
mod gate;
mod listeners;
#[cfg(any(target_os = "android", test))]
mod local_pty;
mod metrics;
mod packages;
mod panels;
mod power;
mod rdp;
mod ssh;
mod store;
mod tasks;
mod termux;
mod units;
use russh::keys::{HashAlg, PublicKey};
use std::sync::LazyLock;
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
