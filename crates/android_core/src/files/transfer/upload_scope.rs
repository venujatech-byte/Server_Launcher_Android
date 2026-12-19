//! One exact upload on an already-authenticated session. No login, generic
//! command access, connection migration, Android service, or automatic retry.
use super::*;
use tokio::sync::watch;

struct Target {
    folder: String,
    name: String,
    size: u64,
}

enum Phase {
    Ready(Target),
    Open(Transfer),
    Taken,
}

pub(super) struct UploadScope {
    phase: Mutex<Phase>,
    revoked: watch::Sender<bool>,
}

impl UploadScope {
    pub(super) fn new(folder: String, name: String, size: u64) -> Result<Self> {
        reviewed_path(&folder, &name, true)?;
        Ok(Self {
            phase: Mutex::new(Phase::Ready(Target { folder, name, size })),
            revoked: watch::channel(false).0,
        })
    }

    fn release_if_idle(&self) {
        if let Ok(mut phase) = self.phase.try_lock() {
            *phase = Phase::Taken;
        }
    }

    pub(super) fn revoke(&self) {
        self.revoked.send_replace(true);
        self.release_if_idle();
    }

    async fn until_revoked<T>(&self, work: impl Future<Output = Result<T>>) -> Result<T> {
        let mut revocation = self.revoked.subscribe();
        let result = tokio::select! {
            biased;
            _ = revocation.wait_for(|revoked| *revoked) => Err(Unavailable),
            result = work => result,
        };
        if *self.revoked.borrow() {
            self.release_if_idle();
        }
        result
    }

    pub(super) async fn start(
        &self,
        connect: impl Future<Output = Result<RawSftpSession>>,
    ) -> Result<()> {
        self.until_revoked(async {
            let mut phase = self.phase.lock().await;
            let Phase::Ready(_) = &*phase else {
                return Err(Invalid);
            };
            let Phase::Ready(target) = std::mem::replace(&mut *phase, Phase::Taken) else {
                unreachable!();
            };
            // Consume the prior approval before opening any channel. A failure
            // cannot be queued again or supplied with a substitute client.
            let transfer = Transfer::upload(
                connect.await?,
                target.folder,
                &target.name,
                Some(target.size),
            )
            .await?;
            *phase = Phase::Open(transfer);
            Ok(())
        })
        .await
    }

    pub(super) async fn write(&self, bytes: Vec<u8>) -> Result<()> {
        self.until_revoked(async {
            let mut phase = self.phase.lock().await;
            let Phase::Open(transfer) = &mut *phase else {
                return Err(Invalid);
            };
            transfer.push(bytes).await
        })
        .await
    }

    pub(super) async fn finish(&self, publish: bool) -> Result<()> {
        self.until_revoked(async {
            let mut phase = self.phase.lock().await;
            let Phase::Open(_) = &*phase else {
                return Err(Invalid);
            };
            let Phase::Open(transfer) = std::mem::replace(&mut *phase, Phase::Taken) else {
                unreachable!();
            };
            // If RENAME was sent but no ACK returned, its outcome is unknown.
            // Neither this grant nor a new session may retry or remove it here.
            transfer.finish(publish).await
        })
        .await
    }
}

#[derive(uniffi::Object)]
pub struct ScopedRemoteUpload {
    owner: Arc<Session>,
    scope: UploadScope,
}

#[uniffi::export]
impl Session {
    /// Create an inert upload-only object for this exact session and destination.
    /// This opens no channel. Owner retirement still revokes access to the transport.
    pub fn prepare_scoped_upload(
        self: Arc<Self>,
        folder: String,
        name: String,
        size: u64,
    ) -> Result<Arc<ScopedRemoteUpload>> {
        if !self.connected() {
            return Err(Unavailable);
        }
        let scope = UploadScope::new(folder, name, size)?;
        Ok(Arc::new(ScopedRemoteUpload { owner: self, scope }))
    }
}

#[uniffi::export]
impl ScopedRemoteUpload {
    pub async fn start(self: Arc<Self>) -> Result<()> {
        bounded(self.owner.clone(), async move {
            self.scope.start(open(&self.owner)).await
        })
        .await
    }

    pub async fn write_block(self: Arc<Self>, bytes: Vec<u8>) -> Result<()> {
        bounded(
            self.owner.clone(),
            async move { self.scope.write(bytes).await },
        )
        .await
    }

    pub async fn publish(self: Arc<Self>) -> Result<()> {
        bounded(
            self.owner.clone(),
            async move { self.scope.finish(true).await },
        )
        .await
    }

    /// Discard only this still-authorized private staged upload. Does not retry.
    pub async fn discard(self: Arc<Self>) -> Result<()> {
        bounded(
            self.owner.clone(),
            async move { self.scope.finish(false).await },
        )
        .await
    }

    /// Revoke this one capability, not other operations on the SSH session.
    /// A wire request already sent may still take effect.
    pub fn revoke(&self) {
        self.scope.revoke();
    }
}
