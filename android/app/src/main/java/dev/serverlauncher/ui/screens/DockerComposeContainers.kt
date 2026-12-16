package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import dev.serverlauncher.data.EngineLocation
import dev.serverlauncher.data.EnginePage
import dev.serverlauncher.data.messageId
import dev.serverlauncher.data.validComposeProjectName
import dev.serverlauncher.ui.kit.ScreenScaffold
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.DockerView
import uniffi.server_launcher_core.PanelRow
import uniffi.server_launcher_core.RemoteException

/** A read-only observation of one daemon label, never a Compose config or command. */
@Composable
internal fun DockerComposeContainers(a: Actions, item: EngineLocation, back: () -> Unit) {
    val owner = a.verifiedSession ?: return
    val connection = a.connection
    val name = item.id
    if (a.preview || a.covered || !validComposeProjectName(name) ||
        item.page != EnginePage.ComposeProjectContainers || item.label != name || item.project.isNotEmpty()) return
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    key(a.workspace, connection, owner, name, lifecycle, view) {
        val latest by rememberUpdatedState(a)
        val scope = rememberCoroutineScope()
        var job by remember { mutableStateOf<Job?>(null) }
        var result by remember { mutableStateOf<RemoteRead<List<PanelRow>>?>(null) }
        var query by remember { mutableStateOf("") }
        fun owns() = !latest.preview && !latest.covered && latest.workspace == a.workspace &&
            latest.connection === connection && latest.verifiedSession === owner &&
            view.hasWindowFocus() && lifecycle.currentState == Lifecycle.State.RESUMED
        fun clear() { job?.cancel(); job = null; result = null; query = "" }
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
        val observation = result
        val rows = observation?.value.orEmpty()
        val needle = query.trim()
        val visible = remember(rows, needle) {
            if (needle.isEmpty()) rows else rows.filter {
                it.id.contains(needle,true) || it.title.contains(needle,true) || it.state.contains(needle,true)
            }
        }
        ScreenScaffold(s(R.string.engine_compose_selected), name, back, scroll = false) {
            if (rows.isNotEmpty()) ProjectSearch(query,s(R.string.engine_filter)) { query = it.take(128) }
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(s(R.string.engine_compose_label_scope), style = Body, color = Muted)
                    when {
                        job != null -> Text(s(R.string.service_loading), style = Body, color = Muted)
                        observation == null -> TextButton({
                            if (job == null && result == null && owns()) {
                                val pending = scope.launch(start = CoroutineStart.LAZY) {
                                    try {
                                        val found: RemoteRead<List<PanelRow>> = try {
                                            RemoteRead(owner.dockerDetail(DockerView.COMPOSE_PROJECT_CONTAINERS,name,""))
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (failure: RemoteException) {
                                            RemoteRead(error = failure.messageId())
                                        } catch (_: Exception) {
                                            RemoteRead(error = R.string.remote_failed)
                                        }
                                        if (isActive && owns()) result = found
                                    } finally { if (job === coroutineContext[Job]) job = null }
                                }
                                job = pending
                                pending.start()
                            }
                        }) { Text(s(R.string.engine_compose_label_read)) }
                        observation.error != 0 -> WorkspaceNotice(s(R.string.engine_compose_label_unavailable),
                            s(observation.error), true)
                        rows.isEmpty() -> Text(s(R.string.engine_compose_label_empty), style = Body, color = Muted)
                        else -> {
                            Text(s(R.string.engine_summary,visible.size,rows.size), style = Label, color = Ink)
                            if (visible.isEmpty()) Text(s(R.string.engine_empty), style = Body, color = Muted)
                        }
                    }
                }
                items(visible, key = { it.id }) { row -> EngineRow(EnginePage.ComposeProjectContainers,row,null) }
            }
        }
    }
}
