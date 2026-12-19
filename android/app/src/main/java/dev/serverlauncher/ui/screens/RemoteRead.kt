package dev.serverlauncher.ui.screens

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.serverlauncher.R
import dev.serverlauncher.data.messageId
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.server_launcher_core.*

internal data class RemoteRead<T>(val value: T? = null, val error: Int = 0)

/** One timer after the previous read completes. No queued ticks on pause, errors or screen exit. */
internal suspend fun awaitNextRead(cadence: State<Int>) {
    val seconds = cadence.value
    if (seconds > 0) withTimeoutOrNull(seconds * 1_000L) {
        snapshotFlow { cadence.value }.first { it != seconds }
    }
    if (cadence.value == 0) snapshotFlow { cadence.value }.first { it > 0 }
}

@Composable
internal fun <T> remoteRead(
    a: Actions, identity: Any, refresh: Int, follow: Boolean = false, intervalSeconds: Int = 5,
    minimumState: Lifecycle.State = Lifecycle.State.STARTED, read: suspend (Session) -> T
): RemoteRead<T> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val session = a.verifiedSession
    if (a.deviceWorkspace) return RemoteRead(error = R.string.select_linux)
    if (a.connection == null) return RemoteRead(error = R.string.connect_first)
    if (session == null) return RemoteRead(error = if (a.connection.busy) R.string.connecting
        else a.connection.error.takeIf { it != 0 } ?: R.string.connect_first)
    val cadence = rememberUpdatedState(if (follow) intervalSeconds.coerceIn(1, 60) else 0)
    return key(a.workspace, session, lifecycle, identity, refresh, a.covered, a.preview, minimumState) {
        produceState(RemoteRead<T>()) {
            if (a.covered || a.preview) return@produceState
            lifecycle.repeatOnLifecycle(minimumState) {
                try {
                    do {
                        value = try {
                            RemoteRead(read(session))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: RemoteException) {
                            RemoteRead(error = e.messageId())
                        } catch (_: Exception) {
                            RemoteRead(error = R.string.remote_failed)
                        }
                        if (value.error != 0) awaitCancellation()
                        awaitNextRead(cadence)
                    } while (true)
                } finally {
                    value = RemoteRead()
                }
            }
        }.value
    }
}

@Composable
internal fun RemoteReadStatus(a: Actions, state: RemoteRead<*>) {
    if (a.verifiedSession == null && LocalManagedSshPending.current) return
    when {
        state.error != 0 -> Rows {
            ListRow(R.drawable.ic_link, s(R.string.project_ssh_status), s(state.error), Tone.Warn,
                if (a.deviceWorkspace) a.panel else ({ a.go(Page.Overview) }))
        }
        state.value == null -> Text(s(R.string.service_loading), style = Body, color = Muted)
    }
}
