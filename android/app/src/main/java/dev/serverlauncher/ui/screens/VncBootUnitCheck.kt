package dev.serverlauncher.ui.screens

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.Body
import dev.serverlauncher.ui.theme.Label
import dev.serverlauncher.ui.theme.Muted
import kotlinx.coroutines.*
import uniffi.server_launcher_core.VncBootUnit

/** Enablement metadata for known system templates; no checks or writes on page entry. */
@Composable
internal fun VncBootUnitCheck(a: Actions, enabled: Boolean, currentScope: () -> Boolean) {
    Text(s(R.string.manager_vnc_boot_title),style = Label)
    Text(s(R.string.manager_vnc_boot_scope),style = Body,color = Muted)
    val owner = a.verifiedSession
    if (!enabled || owner == null) {
        Text(s(R.string.not_checked),style = Body,color = Muted)
        return
    }
    val view = LocalView.current
    val window = LocalWindowInfo.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val current by rememberUpdatedState(a)
    val inSetup by rememberUpdatedState(currentScope)
    key(a.workspace,owner,view,lifecycle) {
        val scope = rememberCoroutineScope()
        var pending by remember { mutableStateOf<Job?>(null) }
        var result by remember { mutableStateOf<RemoteRead<List<VncBootUnit>>?>(null) }
        fun owns() = !current.preview && !current.covered && current.verifiedSession === owner &&
            view.isAttachedToWindow && view.hasWindowFocus() && window.isWindowFocused &&
            lifecycle.currentState == Lifecycle.State.RESUMED && inSetup()
        fun read() {
            if (pending != null || !owns()) return
            result = null
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    if (!owns()) return@launch
                    val rows = try {
                        owner.vncBootUnits()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (isActive && owns() && pending === coroutineContext[Job]) {
                        result = if (rows == null) RemoteRead(error = R.string.manager_vnc_boot_unknown)
                            else RemoteRead(rows)
                    }
                } finally {
                    if (pending === coroutineContext[Job]) pending = null
                }
            }
            pending = job
            job.start()
        }
        TextButton(::read,enabled = pending == null && owns()) { Text(s(R.string.manager_vnc_boot_check)) }
        val observed = result.takeIf { owns() }
        val units = observed?.value
        when {
            pending != null -> Text(s(R.string.service_loading),style = Body,color = Muted)
            units == null -> Text(s(observed?.error ?: R.string.not_checked),style = Body,color = Muted)
            units.isEmpty() -> Text(s(R.string.manager_vnc_boot_none),style = Body,color = Muted)
            else -> units.forEach { unit ->
                Text(s(if (unit.runtimeOnly) R.string.manager_vnc_boot_runtime else
                    R.string.manager_vnc_boot_enabled,unit.name),style = Body)
            }
        }
    }
}
