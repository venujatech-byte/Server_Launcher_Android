package dev.serverlauncher.data

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Host
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uniffi.server_launcher_core.*

class Connection(val host: Host) {
    private val lock = Mutex()
    private var generation = 0
    var session by mutableStateOf<Session?>(null)
        private set
    var stats by mutableStateOf<Summary?>(null)
        private set
    var error by mutableIntStateOf(0)
        private set
    var busy by mutableStateOf(false)
        private set

    fun close() {
        generation++
        session?.close()
        session = null
        stats = null
    }

    suspend fun load(refresh: Boolean = false, allowUnchecked: Boolean = false) {
        val config = host.config ?: return
        if (!config.strict && !allowUnchecked && session == null) return
        val epoch = generation
        lock.withLock {
            if (generation != epoch) return
            if (!refresh && session?.connected() == true && stats != null) return
            busy = true
            error = 0
            try {
                if (session?.connected() != true) {
                    session?.close()
                    session = null
                    val next = connectSaved(host.id)
                    if (generation != epoch) { next.close(); return }
                    session = next
                }
                val result = session?.summary()
                if (generation == epoch) stats = result
            } catch (e: RemoteException) {
                if (generation == epoch) {
                    close()
                    error = e.messageId()
                }
            } finally { busy = false }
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
