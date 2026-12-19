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
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.UnitMainFileLocation

/** Lists names only from the protected unit directory; this is not general Files navigation. */
@Composable
internal fun UnitContainingFolder(
    a: Actions, user: Boolean, unit: String, path: String?, visit: Any, revision: Int,
    currentScope: () -> Boolean,
) {
    val owner = a.verifiedSession ?: return
    if (a.covered || a.preview || a.deviceWorkspace || path == null ||
        !mainUnitPreviewAllowed(user,unit,path)) return
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val current by rememberUpdatedState(a)
    val stillCurrent by rememberUpdatedState(currentScope)
    val vault by VaultLease.owners.state.collectAsState()
    val ticket = vault.id
    key(a.workspace,owner,unit,path,visit,revision,view,lifecycle,ticket) {
        val gate = remember { UnitFolderGate(a.workspace,owner) }
        val scope = rememberCoroutineScope()
        var work by remember { mutableStateOf<Job?>(null) }
        var folder by remember { mutableStateOf<UnitMainFileLocation?>(null) }
        var failed by remember { mutableStateOf(false) }
        fun allowed() = gate.allows(current.workspace,current.verifiedSession,stillCurrent(),
            VaultLease.current(ticket),view.isAttachedToWindow && view.hasWindowFocus() &&
                lifecycle.currentState == Lifecycle.State.RESUMED,
            !current.covered && !current.preview && !current.deviceWorkspace)
        fun clear() {
            val old = work
            work = null
            folder = null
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
        Spacer(Modifier.height(12.dp))
        Card {
            Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s(R.string.service_folder_title),style = Section,color = Ink)
                Text(s(R.string.service_folder_scope),style = Body,color = Muted)
                TextButton(enabled = work == null,onClick = {
                    if (work == null && allowed()) {
                        if (folder != null) clear()
                        else {
                            failed = false
                            val next = scope.launch(start = CoroutineStart.LAZY) {
                                val token = coroutineContext[Job]
                                try {
                                    if (!allowed()) return@launch
                                    val found = owner.unitMainFileLocation(unit,path)
                                    if (isActive && work === token && allowed()) {
                                        if (found.directory == path.substringBeforeLast('/') &&
                                            found.names.size in 1..96 && found.names.first() == unit) folder = found
                                        else failed = true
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
                    }
                }) {
                    Text(s(if (folder == null) R.string.service_folder_open else R.string.service_folder_close))
                }
                if (work != null) Text(s(R.string.service_loading),style = Body,color = Muted)
                else if (failed) Text(s(R.string.service_folder_unavailable),style = Body,color = Muted)
                else folder?.let { shown ->
                    Text(shown.directory,style = Mono,color = Ink)
                    Text(s(R.string.service_folder_selected,unit),style = Label,color = Ink)
                    val nearby = remember(shown) { shown.names.drop(1).joinToString("\n",transform = ::readableOutput) }
                    if (nearby.isNotEmpty()) Text(nearby,style = Mono,color = Muted)
                    if (shown.partial) Text(s(R.string.service_folder_partial),style = Body,color = Muted)
                }
            }
        }
    }
}
