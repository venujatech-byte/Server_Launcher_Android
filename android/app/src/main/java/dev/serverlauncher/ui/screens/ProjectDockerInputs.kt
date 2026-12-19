package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.outputChunks
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.DockerBuildInput
import uniffi.server_launcher_core.DockerBuildInputState
import uniffi.server_launcher_core.DockerBuildInputs
import uniffi.server_launcher_core.SavedServer
import uniffi.server_launcher_core.Session

/** Explicit private read. No output goes through command history, copy or export. */
@Composable
internal fun ProjectDockerInputs(a: Actions, server: SavedServer, close: () -> Unit) {
    val selected = remember(server) { server.copy() }
    DockerInputsPreview(a, selected.name, selected.cwd, selected, close,
        ownsInput = { next -> next.servers.firstOrNull { it.port == selected.port } == selected },
        load = { it.previewSavedDockerInputs(selected) })
}

@Composable
internal fun DockerInputsPreview(
    a: Actions, name: String, folder: String, identity: Any, close: () -> Unit,
    ownsInput: (Actions) -> Boolean, load: suspend (Session) -> DockerBuildInputs,
) {
    val owner = a.verifiedSession
    val workspace = a.workspace
    val ticket = VaultLease.owners.state.collectAsState().value.id
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val view = remember(workspace, owner, ticket, identity, lifecycle) { Any() }
    val current by rememberUpdatedState(a)
    val currentInput by rememberUpdatedState(ownsInput)
    var pending by remember(view) { mutableStateOf<Job?>(null) }
    var response by remember(view) { mutableStateOf<DockerBuildInputs?>(null) }
    var failed by remember(view) { mutableStateOf(false) }
    var tab by remember(view) { mutableIntStateOf(0) }
    fun retire() {
        pending?.cancel()
        pending = null
        response = null
        failed = false
    }
    fun owns() = owner != null && !current.preview && !current.covered && current.workspace == workspace &&
        current.verifiedSession === owner && VaultLease.current(ticket) &&
        currentInput(current)
    val focused = reviewWindowFocus(view, ::retire)
    fun foreground() = owns() && lifecycle.currentState == Lifecycle.State.RESUMED && focused()
    val visible = owns()
    LaunchedEffect(view, visible) { if (!visible) retire() }
    DisposableEffect(view, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_DESTROY) retire()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            retire()
        }
    }
    fun read() {
        val session = owner ?: return
        if (pending != null || !foreground()) return
        response = null
        failed = false
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val running = coroutineContext[Job]
            try {
                if (foreground()) {
                    val observed = load(session)
                    if (isActive && pending === running && foreground()) response = observed
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (pending === running && foreground()) failed = true
            } finally {
                if (pending === running) pending = null
            }
        }
        pending = job
        job.start()
    }
    val back = { retire(); close() }
    BackHandler { back() }
    SecureWindow()
    // Hide the body in the first ineligible frame, even before its coroutine is retired.
    val snapshot = response.takeIf { visible && foreground() }
    ScreenScaffold(s(R.string.project_build_inputs), if (visible) readableOutput(name) else "", back, scroll = false, actions = {
        BottomActions(s(if (pending != null) R.string.project_build_inputs_loading else R.string.project_build_inputs_read),
            ::read, icon = R.drawable.ic_file_text, enabled = visible && pending == null)
    }) {
        if (visible) {
            KeyValueCard(s(R.string.engine_directory) to readableOutput(folder))
            Spacer(Modifier.height(8.dp))
        }
        if (snapshot != null) SegmentedTabs(listOf(s(R.string.project_build_inputs_dockerfile),
            s(R.string.project_build_inputs_ignore), s(R.string.project_build_inputs_context)), tab) { tab = it }
        val dockerfileTitle = s(R.string.project_build_inputs_dockerfile)
        key(tab) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when {
                    !visible -> item { Text(s(R.string.project_build_inputs_unavailable), color = Dim, style = Body) }
                    snapshot == null -> item {
                        val message = if (failed) R.string.project_build_inputs_read_failed else R.string.project_build_inputs_notice
                        WorkspaceNotice(s(R.string.project_build_inputs), s(message), failed)
                    }
                    tab == 0 -> filePreview(dockerfileTitle, snapshot.dockerfile)
                    tab == 1 -> {
                        item {
                            val precedence = when {
                                snapshot.dockerfileIgnore.state == DockerBuildInputState.READABLE ->
                                    R.string.project_build_inputs_specific_first
                                snapshot.dockerfileIgnore.state == DockerBuildInputState.UNAVAILABLE ->
                                    R.string.project_build_inputs_specific_unknown
                                else -> R.string.project_build_inputs_root_rules
                            }
                            Text(s(precedence), color = Muted, style = Body)
                        }
                        filePreview(".dockerignore", snapshot.dockerignore)
                        filePreview("Dockerfile.dockerignore", snapshot.dockerfileIgnore)
                    }
                    else -> {
                        item {
                            Text(s(R.string.project_build_inputs_context_note), color = Muted, style = Body)
                            if (snapshot.partial) Text(s(R.string.project_build_inputs_partial), color = Orange, style = Body)
                            if (snapshot.topNames.isEmpty())
                                Text(s(R.string.project_build_inputs_none_shown), color = Dim, style = Body)
                        }
                        items(snapshot.topNames, key = { "build-context:$it" }) { name ->
                            Text(name, color = Ink, style = Mono)
                        }
                    }
                }
                if (snapshot != null) item {
                    WorkspaceNotice(s(R.string.engine_build), s(R.string.project_build_inputs_build_separate))
                }
            }
        }
    }
}

private fun LazyListScope.filePreview(title: String, file: DockerBuildInput) {
    item(key = "build-file-title:$title") { SectionHeader(title) }
    val body = file.text
    if (file.state == DockerBuildInputState.READABLE && !body.isNullOrEmpty()) {
        items(outputChunks(body)) { chunk ->
            Text(readableOutput(chunk), Modifier.fillMaxWidth().background(Inset).padding(horizontal = 12.dp),
                color = Ink, style = Mono)
        }
    } else item {
        val text = when (file.state) {
            DockerBuildInputState.READABLE -> R.string.project_build_inputs_empty_file
            DockerBuildInputState.MISSING -> R.string.project_build_inputs_missing
            DockerBuildInputState.UNAVAILABLE -> R.string.project_build_inputs_file_unavailable
        }
        Text(s(text), color = Dim, style = Body)
    }
}
