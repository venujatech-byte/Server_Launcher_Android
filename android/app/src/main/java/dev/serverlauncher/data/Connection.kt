package dev.serverlauncher.data

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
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
    try { retire() } finally { close() }
}

class Connection(val host: Host) {
    private val lock = Mutex()
    private var generation = 0
    private var pending: Job? = null
    var session by mutableStateOf<Session?>(null)
        private set
    var stats by mutableStateOf<Summary?>(null)
        private set
    var error by mutableIntStateOf(0)
        private set
    var busy by mutableStateOf(false)
        private set

    fun close() {
        pending?.cancel()
        reset()
    }

    private fun reset() {
        generation++
        session?.retireAndClose()
        session = null
        stats = null
    }

    suspend fun load(refresh: Boolean = false, unlocked: Boolean = false) {
        val config = host.config ?: return
        if (!hasVerifiedRoute(config.strict, config.address, host.info?.fingerprint)) {
            close()
            error = R.string.trust_needed
            return
        }
        val epoch = generation
        lock.withLock {
            if (generation != epoch) return
            if (!refresh && session?.connected() == true && stats != null) return
            pending = currentCoroutineContext().job
            busy = true
            error = 0
            try {
                if (session?.connected() != true) {
                    if (config.unlock && !unlocked) { error = R.string.unlock_needed; return }
                    session?.retireAndClose()
                    session = null
                    val next = connectSaved(host.id)
                    if (generation != epoch) { next.retireAndClose(); return }
                    session = next
                }
                val result = session?.summary()
                if (generation == epoch) stats = result
            } catch (e: RemoteException) {
                if (generation == epoch) {
                    reset()
                    error = e.messageId()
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
    is RemoteException.Permission -> R.string.permission_denied
    else -> R.string.remote_failed
}

@Composable
fun rememberConnection(host: Host?): Connection? {
    val connection = remember(host) { host?.takeIf { it.config != null }?.let(::Connection) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(connection, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) connection?.close()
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
        val host = connection.host
        val config = host.config ?: return@LaunchedEffect
        val configured = if (config.passwordAuth) host.identity?.hasPassword == true else host.identity?.publicKey != null
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (configured && config.strict && !config.unlock && !host.info?.fingerprint.isNullOrEmpty()) connection.load()
            val session = connection.session ?: return@repeatOnLifecycle
            try {
                callbackFlow {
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
    return history
}
