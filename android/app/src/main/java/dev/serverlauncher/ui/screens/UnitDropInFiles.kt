package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.UnitDropInPaths

/** One explicit selection; picking another path retires this token even if picked again. */
private class DropInSelection(val path: String)

@Composable
internal fun UnitDropInFiles(
    a: Actions, user: Boolean, unit: String, visit: Any, revision: Int, currentScope: () -> Boolean,
) {
    val owner = a.verifiedSession ?: return
    if (a.covered || a.preview || a.deviceWorkspace) return
    Spacer(Modifier.height(12.dp))
    if (user || !ordinaryService.matches(unit)) {
        Text(s(R.string.service_drop_in_unsupported),style = Body,color = Muted)
        return
    }
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latest by rememberUpdatedState(a)
    val stillCurrent by rememberUpdatedState(currentScope)
    val vault by VaultLease.owners.state.collectAsState()
    val ticket = vault.id
    key(a.workspace,owner,unit,visit,revision,view,lifecycle,ticket) {
        val gate = remember { UnitFolderGate(a.workspace,owner) }
        val scope = rememberCoroutineScope()
        var work by remember { mutableStateOf<Job?>(null) }
        var paths by remember { mutableStateOf<UnitDropInPaths?>(null) }
        var selection by remember { mutableStateOf<DropInSelection?>(null) }
        var failed by remember { mutableStateOf(false) }
        fun allowed() = gate.allows(latest.workspace,latest.verifiedSession,stillCurrent(),
            VaultLease.current(ticket),view.isAttachedToWindow && view.hasWindowFocus() &&
                lifecycle.currentState == Lifecycle.State.RESUMED,
            !latest.covered && !latest.preview && !latest.deviceWorkspace)
        fun clear() {
            val old = work
            work = null
            paths = null
            selection = null
            failed = false
            old?.cancel()
        }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { clear() }
        DisposableEffect(view) {
            val tree = view.viewTreeObserver
            val listener = ViewTreeObserver.OnWindowFocusChangeListener { if (!it) clear() }
            tree.addOnWindowFocusChangeListener(listener)
            onDispose {
                if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener)
                clear()
            }
        }
        Card {
            Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s(R.string.service_drop_ins),style = Section,color = Ink)
                TextButton(enabled = work == null,onClick = {
                    if (work == null && allowed()) {
                        clear()
                        val next = scope.launch(start = CoroutineStart.LAZY) {
                            val token = coroutineContext[Job]
                            try {
                                if (!allowed()) return@launch
                                val found = owner.unitDropInPaths(unit)
                                if (isActive && work === token && allowed()) {
                                    if (found.paths.size <= 24 && found.paths.all { dropInPreviewAllowed(false,unit,it) }) {
                                        paths = found
                                    } else failed = true
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                if (isActive && work === token && allowed()) failed = true
                            } finally {
                                if (work === token) work = null
                            }
                        }
                        work = next
                        next.start()
                    }
                }) { Text(s(R.string.service_drop_ins_check)) }
                if (work != null) Text(s(R.string.service_loading),style = Body,color = Muted)
                else if (failed) Text(s(R.string.service_drop_in_unavailable),style = Body,color = Muted)
                else paths?.let { reported ->
                    if (reported.paths.isEmpty()) Text(s(R.string.service_drop_in_none),style = Body,color = Muted)
                    else Text(s(R.string.service_drop_in_choices),style = Body,color = Muted)
                    reported.paths.forEach { path ->
                        TextButton({
                            if (allowed() && paths === reported) selection = DropInSelection(path)
                        },enabled = selection?.path != path) { Text(path,style = Mono) }
                    }
                    if (reported.partial) Text(s(R.string.service_drop_in_partial),style = Body,color = Muted)
                }
            }
        }
        val chosen = selection
        if (chosen != null) UnitFilePreview(a,false,unit,chosen.path,chosen,revision,true) {
            selection === chosen && allowed()
        }
    }
}
