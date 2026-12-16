package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.messageId
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.Body
import dev.serverlauncher.ui.theme.Muted
import kotlinx.coroutines.*
import uniffi.server_launcher_core.ManagerReadiness
import uniffi.server_launcher_core.RemoteException

/** A check is requested once, never restored/reissued with another account, scope or focus. */
@Composable
internal fun ServiceManagerCheck(a: Actions, user: Boolean) {
    if (a.covered || a.preview) return
    val owner = a.verifiedSession ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = LocalView.current
    key(a.workspace, owner, user, lifecycle, view) {
        val current by rememberUpdatedState(a)
        val scope = rememberCoroutineScope()
        var job by remember { mutableStateOf<Job?>(null) }
        var result by remember { mutableStateOf<Int?>(null) }
        fun owns() = !current.preview && !current.covered && current.verifiedSession === owner &&
            view.hasWindowFocus() && lifecycle.currentState == Lifecycle.State.RESUMED
        fun clear() {
            job?.cancel()
            job = null
            result = null
        }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { clear() }
        DisposableEffect(view) {
            val tree = view.viewTreeObserver
            val listen = ViewTreeObserver.OnWindowFocusChangeListener { if (!it) clear() }
            tree.addOnWindowFocusChangeListener(listen)
            onDispose {
                if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listen)
                clear()
            }
        }
        TextButton(enabled = job == null, onClick = {
            if (job == null && owns()) {
                result = null
                val pending = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        val label = try {
                            readinessLabel(owner.systemdReadiness(user))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: RemoteException) {
                            e.messageId()
                        } catch (_: Exception) {
                            R.string.remote_failed
                        }
                        if (isActive && owns()) result = label
                    } finally {
                        if (job === coroutineContext[Job]) job = null
                    }
                }
                job = pending
                pending.start()
            }
        }) { Text(s(R.string.service_manager_check)) }
        val label = if (job != null) R.string.service_loading else result
        if (label != null) Text(s(label), style = Body, color = Muted)
    }
}

private fun readinessLabel(state: ManagerReadiness): Int = when (state) {
    ManagerReadiness.CLI_MISSING -> R.string.service_manager_missing
    ManagerReadiness.UNAVAILABLE -> R.string.service_manager_unavailable
    ManagerReadiness.RUNNING -> R.string.service_manager_running
    ManagerReadiness.DEGRADED -> R.string.service_manager_degraded
    ManagerReadiness.OTHER_STATE -> R.string.service_manager_other
}
