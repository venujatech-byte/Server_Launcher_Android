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
import uniffi.server_launcher_core.Session
import uniffi.server_launcher_core.RemoteException

/** An explicit one-shot read scoped to the same focused foreground SSH session. */
@Composable
internal fun ForegroundStatusCheck(
    a: Actions, target: Any, title: String, failed: Int = 0, currentScope: () -> Boolean = { true },
    read: suspend (Session) -> Int,
) {
    if (a.covered || a.preview) return
    val owner = a.verifiedSession ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = LocalView.current
    key(a.workspace, owner, target, lifecycle, view) {
        val current by rememberUpdatedState(a)
        val stillCurrent by rememberUpdatedState(currentScope)
        val scope = rememberCoroutineScope()
        var job by remember { mutableStateOf<Job?>(null) }
        var result by remember { mutableStateOf<Int?>(null) }
        fun owns() = !current.preview && !current.covered && current.verifiedSession === owner &&
            view.hasWindowFocus() && lifecycle.currentState == Lifecycle.State.RESUMED && stillCurrent()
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
                        // The optional route/visit owner can change before the lazy job starts.
                        if (!stillCurrent()) return@launch
                        val label = try {
                            read(owner)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: RemoteException) {
                            failed.takeIf { it != 0 } ?: e.messageId()
                        } catch (_: Exception) {
                            failed.takeIf { it != 0 } ?: R.string.remote_failed
                        }
                        if (isActive && owns()) result = label
                    } finally {
                        if (job === coroutineContext[Job]) job = null
                    }
                }
                job = pending
                pending.start()
            }
        }) { Text(title) }
        val label = if (job != null) R.string.service_loading else result
        if (label != null) Text(s(label), style = Body, color = Muted)
    }
}
