package dev.serverlauncher.ui.screens

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.DockerProgress
import uniffi.server_launcher_core.ReviewedTask
import uniffi.server_launcher_core.Session

internal class PreparedWork(
    val preview: String,
    val release: () -> Unit = {},
    val progress: ((ULong) -> DockerProgress?)? = null,
    val execute: suspend () -> ExecutionOutput
)

internal class WorkRequest(
    val workspace: String,
    val kind: ActivityKind,
    val notice: Int,
    val matches: (Actions) -> Boolean,
    val prepare: () -> PreparedWork?
)

internal fun remoteRequest(a: Actions, kind: ActivityKind, notice: Int, prepare: (Session) -> ReviewedTask?): WorkRequest {
    val session = a.verifiedSession
    return WorkRequest(a.workspace, kind, notice, {
        session != null && it.verifiedSession === session
    }) {
        val task = session?.let(prepare) ?: return@WorkRequest null
        try {
            val follow = if (kind == ActivityKind.Docker && task.enableDockerProgress()) task::dockerProgress else null
            PreparedWork(task.preview(), task::close, follow) {
                val result = task.run()
                ExecutionOutput(result.stdout, result.stderr, result.exitCode.toLong(), result.truncated)
            }
        } catch (failure: Exception) {
            task.close()
            throw failure
        }
    }
}

internal fun LazyListScope.outputBlocks(chunks: List<String>, error: Boolean = false) {
    itemsIndexed(chunks) { index, chunk ->
        SelectionContainer {
            Text(readableOutput(if (index == chunks.lastIndex) chunk else chunk.removeSuffix("\n")),
                Modifier.fillMaxWidth().background(Inset)
                    .padding(start = 14.dp, end = 14.dp, top = if (index == 0) 14.dp else 0.dp,
                        bottom = if (index == chunks.lastIndex) 14.dp else 0.dp),
                style = Mono, color = if (error) Red else Muted)
        }
    }
}

@Composable
internal fun ExecutionResult(name: String, result: ExecutionOutput, back: () -> Unit) {
    BackHandler { back() }
    val stdout = remember(result) { outputChunks(result.stdout) }
    val stderr = remember(result) { outputChunks(result.stderr) }
    ScreenScaffold(s(R.string.execution_output), name, back, scroll = false) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                val exit = result.exitCode
                val status = if (exit != null) s(R.string.execution_exit, exit) else s(R.string.execution_unknown)
                val tone = when (result.outcome) {
                    ActivityResultCode.Success -> Tone.Good
                    ActivityResultCode.Failed -> Tone.Danger
                    else -> Tone.Warn
                }
                StatusChip(status, tone)
                Spacer(Modifier.height(12.dp))
                if (result.issue != null || result.exitCode == null)
                    WorkspaceNotice(s(R.string.execution_unknown), result.issue ?: s(R.string.execution_unknown_detail), true)
                if (result.truncated) WorkspaceNotice(s(R.string.execution_limit), s(R.string.execution_limit_detail))
                if (stdout.isEmpty() && stderr.isEmpty()) Text(s(R.string.execution_empty), style = Body, color = Dim)
            }
            if (stdout.isNotEmpty()) {
                item { SectionHeader(s(R.string.execution_stdout)) }
                outputBlocks(stdout)
            }
            if (stderr.isNotEmpty()) {
                item { SectionHeader(s(R.string.execution_stderr)) }
                outputBlocks(stderr, true)
            }
        }
    }
}

/** Preparation and execution are separate. No coroutine effect, rotation or resume starts a task. */
@Composable
internal fun WorkReview(a: Actions, name: String, request: WorkRequest, docker: EngineChange? = null,
                        done: (ExecutionOutput?) -> Unit) {
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val gate = remember(request) { ReviewGate(SystemClock.elapsedRealtime()) }
    var ready by remember(request) { mutableStateOf<PreparedWork?>(null) }
    var error by remember(request) { mutableIntStateOf(0) }
    var running by remember(request) { mutableStateOf(false) }
    val current by rememberUpdatedState(a)
    val finish by rememberUpdatedState(done)
    fun valid() = !current.preview && !current.covered && current.workspace == request.workspace && request.matches(current)
    fun retire() {
        gate.retire()
        if (!running) {
            ready?.release?.invoke()
            ready = null
            if (error == 0) error = R.string.execution_expired
        }
    }
    DisposableEffect(request, lifecycle) {
        val watch = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) retire() }
        lifecycle.addObserver(watch)
        onDispose {
            lifecycle.removeObserver(watch)
            gate.finish()
            // Once admitted, the coroutine owns the prepared task until execute() returns.
            if (!running) ready?.release?.invoke()
            ready = null
        }
    }
    LaunchedEffect(request) {
        if (!valid()) {
            error = R.string.execution_unavailable
            return@LaunchedEffect
        }
        var staged: PreparedWork? = null
        try {
            withContext(Dispatchers.IO) { staged = request.prepare() }
            if (!valid() || error != 0) { retire(); return@LaunchedEffect }
            if (staged == null) {
                error = R.string.execution_unavailable
                return@LaunchedEffect
            }
            ready = staged
            staged = null
            delay(ReviewGate.WINDOW)
            retire()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = R.string.execution_unavailable
        } finally {
            staged?.release?.invoke()
        }
    }
    val currentRoute = valid()
    LaunchedEffect(currentRoute) { if (!currentRoute) retire() }
    val cancel: () -> Unit = {
        retire()
        if (gate.finish()) finish(if (running) ExecutionOutput() else null)
    }
    BackHandler { cancel() }
    val run = {
        val work = ready
        if (!running && work != null) {
            if (!gate.admit(SystemClock.elapsedRealtime(), valid() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))) {
                retire()
            } else {
                running = true
                ActivityLog.record(request.workspace, request.kind, ActivityResultCode.Started)
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    val result = try {
                        work.execute().also { currentCoroutineContext().ensureActive() }
                    } catch (cancelled: CancellationException) {
                        // A timeout inside execute may cancel its own child without cancelling us.
                        if (!currentCoroutineContext().isActive) {
                            ActivityLog.record(request.workspace, request.kind, ActivityResultCode.Warning)
                            throw cancelled
                        }
                        ExecutionOutput()
                    } catch (_: Exception) {
                        ExecutionOutput()
                    } finally {
                        work.release()
                        ready = null
                    }
                    ActivityLog.record(request.workspace, request.kind, result.outcome)
                    if (gate.finish()) finish(if (valid()) result else ExecutionOutput())
                }
            }
        }
    }
    // Use one snapshot in the scaffold, its action bar and the lazy list. A quick
    // native review can complete between their separate subcompositions.
    val prepared = ready
    val chunks = remember(prepared) { prepared?.let { outputChunks(it.preview) }.orEmpty() }
    val follow = prepared?.progress
    if (running && currentRoute && docker != null && follow != null)
        return RunningDockerJob(name, docker, follow, cancel)

    ScreenScaffold(s(R.string.review_command), name, cancel, scroll = false, actions = {
        BottomActions(s(if (running) R.string.execution_waiting else R.string.once), run,
            s(if (running) R.string.execution_leave else R.string.cancel_run), cancel, icon = R.drawable.ic_play,
            enabled = currentRoute && prepared != null && !running && error == 0)
    }) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                when {
                    running -> WorkspaceNotice(s(R.string.execution_waiting), s(R.string.execution_wait_hint))
                    error != 0 -> WorkspaceNotice(s(R.string.execution_blocked), s(error), true)
                    prepared == null -> Text(s(R.string.execution_preparing), style = Body, color = Dim)
                    else -> InfoBanner(Tone.Warn, s(R.string.execution_check), s(request.notice))
                }
                Spacer(Modifier.height(12.dp))
            }
            outputBlocks(chunks)
        }
    }
}
