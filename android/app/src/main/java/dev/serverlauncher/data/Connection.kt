package dev.serverlauncher.data

import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Host
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uniffi.server_launcher_core.*

private fun Session.retireAndClose() {
    // A UniFFI reference held by a transfer or stream may outlive the Kotlin handle.
    try { if (!uniffiIsDestroyed) retire() } finally { close() }
}

/** Remember only how to ask again, never the credential or a browser ticket. */
internal enum class SshReauth { Saved, PasswordOnce, Tailscale }

class Connection(val host: Host,
    private val openSaved: suspend (HostConfig,String) -> Session = ::connectSaved,
    private val openAutomatic: suspend (HostConfig,String,HostAutoMode?) -> Session = ::connectSavedAutomatically,
) {
    private val lock = Mutex()
    private var generation = 0
    private var pending: Job? = null
    private var tailscale: TailscaleSignIn? = null
    internal var automaticStarted by mutableStateOf(false)
        private set
    internal var login by mutableStateOf(SshReauth.Saved)
        private set
    private val manualOnly get() = login != SshReauth.Saved
    private var recoveryAt: Long? = null
    private var suspendedLease = false

    internal fun needsAutomaticRecovery(expected: SshReauth): Boolean {
        if (!automaticStarted || expected == SshReauth.PasswordOnce || busy || lock.isLocked ||
            login != expected || error == R.string.trust_needed) return false
        val peer = session ?: return suspendedLease
        return try { peer.uniffiIsDestroyed || !peer.connected() } catch (_: IllegalStateException) { true }
    }

    /** One launch per lost lease, never a retry loop after a denied or failed new login. */
    internal fun claimAutomaticRecovery(expected: SshReauth): Boolean {
        if (!needsAutomaticRecovery(expected)) return false
        val now = SystemClock.elapsedRealtime()
        val blocked = recoveryAt?.let { now - it < 20_000L } == true
        suspendedLease = false
        reset()
        if (blocked) {
            error = R.string.connection_failed
            return false
        }
        recoveryAt = now
        return true
    }

    internal val browserHandoff get() = session == null && tailscale?.browserHandoff == true
    var session by mutableStateOf<Session?>(null)
        private set
    internal val localDocumentVisit = LocalDocumentVisit()
    private data class AcceptedStats(val owner: Session, val summary: Summary, val uptime: UptimeSample?)
    private var acceptedStats by mutableStateOf<AcceptedStats?>(null)
    val stats: Summary? get() = acceptedStats?.summary

    internal fun uptimeSample(owner: Session): UptimeSample? =
        acceptedStats?.takeIf { it.owner === owner && session === owner }?.uptime
    var error by mutableIntStateOf(0)
        private set
    var busy by mutableStateOf(false)
        private set

    // Result text can contain secrets. Never persist it or transfer it to a new connection.
    internal var dockerJobs by mutableStateOf<List<EngineJob>>(emptyList())
        private set

    internal fun updateDockerJobs(owner: Session?, job: EngineJob?): Boolean {
        if (owner == null || owner !== session) return false
        dockerJobs = if (job == null) emptyList() else dockerJobs.addResult(job)
        return true
    }

    fun close() = retireConnection(false)

    private fun retireConnection(preserveDocument: Boolean) {
        suspendedLease = false
        tailscale?.stop()
        tailscale = null
        pending?.cancel()
        reset(preserveDocument)
    }

    // Per Connection owner, not per composition, resume, dialog or foreground callback.
    internal fun claimAutomatic(): Boolean {
        if (automaticStarted || busy || lock.isLocked || session != null || error != 0) return false
        automaticStarted = true
        return true
    }

    internal suspend fun signInTailscale(check: TailscaleSignIn) {
        if (busy || lock.isLocked || tailscale != null || !check.ready() || session?.connected() == true) return
        tailscale = check
        login = SshReauth.Tailscale
        try { load(refresh = true, unlocked = true, once = check::authenticate) }
        finally { if (tailscale === check) tailscale = null }
    }

    internal fun background() {
        // Only an unadopted login can wait for an explicit browser handoff. Never park a live session.
        if (session == null && pending?.isActive == true && tailscale?.mayPark() == true) return
        val reconnect = session != null && automaticStarted && login != SshReauth.PasswordOnce
        retireConnection(true)
        suspendedLease = reconnect
    }

    internal fun foreground() { tailscale?.resumed() }

    /** Re-approving the same key can leave the remembered profile structurally unchanged. */
    internal fun keyReviewed() {
        if (error == R.string.trust_needed) error = 0
    }

    private fun reset(preserveDocument: Boolean = false) {
        generation++
        clearSession(preserveDocument)
    }

    private fun clearSession(preserveDocument: Boolean = false) {
        localDocumentVisit.retired(preserveDocument)
        dockerJobs = emptyList()
        session?.retireAndClose()
        session = null
        acceptedStats = null
    }

    /** A Refresh for an adopted peer never starts authentication if that peer is gone. */
    internal suspend fun refreshAdopted(peer: Session) = load(refresh = true,only = peer)

    private fun ownsLive(peer: Session): Boolean {
        if (session !== peer) return false
        val live = try { !peer.uniffiIsDestroyed && peer.connected() }
        catch (_: IllegalStateException) { false }
        if (!live) clearSession()
        return live
    }

    /** Explicit sign-ins never queue behind another attempt or fall back to a stored identity. */
    suspend fun load(refresh: Boolean = false, unlocked: Boolean = false,
                     autoForeground: (() -> Boolean)? = null, only: Session? = null,
                     once: (suspend (HostConfig, String) -> Session)? = null) {
        if (autoForeground?.invoke() == false || only != null && !ownsLive(only)) return
        // Resuming a browser must never queue a saved password/key attempt behind Tailscale.
        if (once == null && (tailscale != null || manualOnly && !unlocked && session == null)) return
        val config = host.config ?: return
        val pin = host.info?.fingerprint
        if (pin == null || !hasVerifiedRoute(config.strict, config.address, pin)) {
            close()
            error = R.string.trust_needed
            return
        }
        if (once != null && (lock.isLocked || session?.connected() == true || error == R.string.trust_needed)) return
        val epoch = generation
        lock.withLock {
            if (generation != epoch || !currentCoroutineContext().isActive || autoForeground?.invoke() == false ||
                only != null && !ownsLive(only)) return
            if (!refresh && session?.connected() == true && stats != null) return
            pending = currentCoroutineContext().job
            busy = true
            error = 0
            var attempting = false
            try {
                if (session?.connected() != true) {
                    if (only != null) { if (session === only) clearSession(); return }
                    if (manualOnly && tailscale == null && once == null && !unlocked) return
                    clearSession()
                    if (config.unlock && !unlocked) { error = R.string.unlock_needed; return }
                    if (once == null && config.passwordAuth && host.identity?.hasPassword != true) {
                        error = R.string.ssh_password_required
                        return
                    }
                    if (tailscale == null) login = if (once == null) SshReauth.Saved else SshReauth.PasswordOnce
                    attempting = true
                    val next = when {
                        once != null -> once(config, pin)
                        autoForeground != null -> openAutomatic(config,pin,host.autoMode)
                        else -> openSaved(config, pin)
                    }
                    if (generation != epoch || !currentCoroutineContext().isActive || autoForeground?.invoke() == false) {
                        next.retireAndClose()
                        ActivityLog.record(host.id, ActivityKind.Connection, ActivityResultCode.Cancelled)
                        return
                    }
                    localDocumentVisit.accepted()
                    session = next
                    suspendedLease = false
                    attempting = false
                    ActivityLog.record(host.id, ActivityKind.Connection)
                }
                // Login succeeded independently of the optional shell overview.
                val accepted = session ?: return@withLock
                if (only != null && accepted !== only) return@withLock
                val result = try {
                    accepted.summary()
                } catch (e: RemoteException) {
                    if (e !is RemoteException.Offline && e !is RemoteException.Failed) throw e
                    null
                } catch (e: IllegalStateException) {
                    if (!accepted.uniffiIsDestroyed) throw e
                    throw RemoteException.Offline()
                }
                currentCoroutineContext().ensureActive()
                if (generation == epoch && session === accepted) {
                    val alive = try {
                        !accepted.uniffiIsDestroyed && accepted.connected()
                    } catch (_: IllegalStateException) { false }
                    if (!alive) throw RemoteException.Offline()
                    acceptedStats = result?.let {
                        AcceptedStats(accepted, it, UptimeSample.accepted(it.seconds, SystemClock.elapsedRealtime()))
                    }
                }
            } catch (e: CancellationException) {
                if (attempting) ActivityLog.record(host.id, ActivityKind.Connection, ActivityResultCode.Cancelled)
                throw e
            } catch (e: RemoteException) {
                if (generation == epoch) {
                    reset()
                    error = tailscale?.error?.takeIf { it != 0 } ?: e.messageId()
                    if (attempting) ActivityLog.record(host.id, ActivityKind.Connection, ActivityResultCode.Failed)
                }
            } finally { pending = null; busy = false }
        }
    }
}

fun RemoteException.messageId() = when (this) {
    is RemoteException.Locked -> R.string.unlock_needed
    is RemoteException.Trust -> R.string.trust_needed
    is RemoteException.Missing -> R.string.missing_identity
    is RemoteException.Denied -> R.string.auth_rejected
    is RemoteException.Offline -> R.string.connection_failed
    is RemoteException.DockerDiskDeadline -> R.string.engine_disk_deadline
    is RemoteException.DockerSocketDenied -> R.string.engine_docker_socket_denied
    is RemoteException.DockerSudoPasswordRequired -> R.string.engine_docker_sudo_password_required
    is RemoteException.Permission -> R.string.permission_denied
    else -> R.string.remote_failed
}

@Composable
fun rememberConnection(host: Host?): Connection? {
    val connection = remember(host) { host?.takeIf { it.config != null }?.let(::Connection) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(connection, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) connection?.background()
            if (event == Lifecycle.Event.ON_RESUME) connection?.foreground()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); connection?.close() }
    }
    return connection
}

data class History(val cpu: List<Float> = emptyList(), val memory: List<Float> = emptyList(), val total: Float = 0f)

@Composable
fun rememberMetrics(connection: Connection?, covered: Boolean): History {
    var history by remember(connection) { mutableStateOf(History()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(connection, lifecycle, covered) {
        if (covered || connection == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            snapshotFlow { connection.session }.collectLatest { session ->
                if (session == null || session !== connection.session) return@collectLatest
                try {
                    callbackFlow {
                        if (session !== connection.session) { channel.close(); return@callbackFlow }
                        val stream = session.metrics(object : MetricListener {
                            override fun sample(cpu: Float, usedKib: ULong, totalKib: ULong) {
                                trySend(Triple(cpu, usedKib.toFloat() * 1.024e-6f, totalKib.toFloat() * 1.024e-6f))
                            }
                            override fun ended() { channel.close() }
                        })
                        awaitClose { stream.close() }
                    }.collect { (cpu, memory, total) ->
                        history = History(history.cpu.takeLast(59) + cpu, history.memory.takeLast(59) + memory, total)
                    }
                } finally { history = History() }
            }
        }
    }
    return history
}
