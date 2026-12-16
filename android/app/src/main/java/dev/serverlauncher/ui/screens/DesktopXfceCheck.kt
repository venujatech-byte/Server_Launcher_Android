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
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.VaultOwners
import dev.serverlauncher.data.ViewerProtocol
import dev.serverlauncher.ui.kit.KeyValueCard
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.Body
import dev.serverlauncher.ui.theme.Muted
import kotlinx.coroutines.*
import uniffi.server_launcher_core.XfceSessionVisibility

/** One private desktop prerequisite signal; no command execution by a viewer or local terminal. */
@Composable
internal fun DesktopXfceCheck(a: Actions, protocol: ViewerProtocol, address: String, port: UShort,
                              showing: () -> Boolean) {
    val connection = a.connection ?: return
    val config = connection.host.config ?: return
    if (a.preview || a.covered || (address != config.address && address != "127.0.0.1")) return
    val session = a.verifiedSession ?: return
    val vault by VaultLease.owners.state.collectAsState()
    if (vault.phase != VaultOwners.Phase.Open) return
    val ticket = vault.id
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = LocalView.current
    key(a.workspace, connection, session, ticket, protocol, address, port, view, lifecycle) {
        val workspace = a.workspace
        val current by rememberUpdatedState(a)
        val stillShowing by rememberUpdatedState(showing)
        val scope = rememberCoroutineScope()
        var focused by remember { mutableStateOf(view.hasWindowFocus()) }
        var epoch by remember { mutableIntStateOf(0) }
        var job by remember { mutableStateOf<Job?>(null) }
        var result by remember { mutableStateOf<XfceSessionVisibility?>(null) }
        var failed by remember { mutableStateOf(false) }
        fun owns() = stillShowing() && !current.preview && !current.covered && current.workspace == workspace &&
            current.connection === connection && VaultLease.current(ticket) && view.isAttachedToWindow &&
            view.hasWindowFocus() && lifecycle.currentState == Lifecycle.State.RESUMED &&
            current.verifiedSession === session
        fun clear() {
            epoch++
            val pending = job
            job = null
            result = null
            failed = false
            pending?.cancel()
        }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { clear() }
        DisposableEffect(view) {
            val tree = view.viewTreeObserver
            val listener = ViewTreeObserver.OnWindowFocusChangeListener {
                focused = it
                if (!it) clear()
            }
            tree.addOnWindowFocusChangeListener(listener)
            focused = view.hasWindowFocus()
            onDispose {
                if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener)
                clear()
            }
        }

        fun sample(action: Int) {
            if (epoch != action || job != null || !owns()) return
            result = null
            failed = false
            val request = scope.launch(start = CoroutineStart.LAZY) {
                val token = coroutineContext[Job]
                try {
                    if (!isActive || job !== token || epoch != action || !owns()) return@launch
                    val reading = try {
                        session.xfceSessionVisibility()
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        null
                    }
                    if (isActive && job === token && epoch == action && owns()) {
                        result = reading
                        failed = reading == null
                    }
                } finally {
                    if (job === token) job = null
                }
            }
            job = request
            if (!request.start()) clear()
        }
        val action = epoch
        // Compose click semantics can invoke the current callback on a reused node.
        // Retire the old input node as well as its callback whenever focus is lost.
        key(action) {
            TextButton(enabled = focused && job == null, onClick = { sample(action) }) {
                Text(s(R.string.viewer_xfce_check))
            }
        }
        Text(s(R.string.viewer_xfce_hint), style = Body, color = Muted)
        when {
            job != null -> Text(s(R.string.service_loading), style = Body, color = Muted)
            failed -> Text(s(R.string.viewer_xfce_unavailable), style = Body, color = Muted)
            else -> result?.let {
                val found = s(R.string.viewer_xfce_visible)
                val missing = s(R.string.viewer_xfce_not_visible)
                KeyValueCard(
                    s(R.string.viewer_xfce_entry) to if (it.entryVisible) found else missing,
                    s(R.string.viewer_xfce_launcher) to if (it.launcherExecutable) s(R.string.viewer_xfce_executable) else missing,
                )
            }
        }
    }
}
