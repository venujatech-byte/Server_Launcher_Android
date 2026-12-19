package dev.serverlauncher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.data.Interpreter
import dev.serverlauncher.data.Snippet
import dev.serverlauncher.data.outputChunks
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.BottomActions
import dev.serverlauncher.ui.kit.ScreenScaffold
import dev.serverlauncher.ui.kit.SectionHeader
import dev.serverlauncher.ui.kit.SegmentedTabs
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import uniffi.server_launcher_core.ConsoleCommandProgress
import uniffi.server_launcher_core.ConsoleInterpreter
import uniffi.server_launcher_core.PreparedConsoleCommand

/** The existing WorkReview still admits and accounts for the one run. */
internal fun consoleLiveRequest(a: Actions, item: Snippet, kind: ActivityKind, owns: () -> Boolean): WorkRequest {
    val owner = a.verifiedSession
    return WorkRequest(a.workspace,kind,R.string.console_live_review,{
        owner != null && owns() && it.verifiedSession === owner
    }) {
        val interpreter = if (item.interpreter == Interpreter.Python) ConsoleInterpreter.PYTHON else ConsoleInterpreter.SHELL
        val task = owner?.prepareConsoleCommand(interpreter,item.source,item.directory) ?: return@WorkRequest null
        val tail = ConsoleLiveTail(task)
        try {
            PreparedWork(task.preview(),tail::release,console = tail) {
                val result = task.runOnce()
                ExecutionOutput(result.stdout,result.stderr,result.exitCode.toLong(),result.truncated)
            }
        } catch (failure: Exception) {
            tail.release()
            throw failure
        }
    }
}

/** UI retirement clears the native tail; it does not assert that the remote process stopped. */
internal class ConsoleLiveTail(private val task: PreparedConsoleCommand) {
    private val retired = AtomicBoolean()
    fun sample(after: ULong): ConsoleCommandProgress? = if (retired.get()) null else task.progress(after)
    fun retire() {
        if (retired.compareAndSet(false,true)) task.retire()
    }
    fun release() {
        try { retire() } finally { task.close() }
    }
}

@Composable
internal fun RunningConsoleCommand(name: String, tail: ConsoleLiveTail, owns: () -> Boolean, leave: () -> Unit) {
    val current by rememberUpdatedState(owns)
    var stream by remember(tail) { mutableStateOf(ConsoleLiveStream.All) }
    var snapshot by remember(tail) { mutableStateOf<ConsoleCommandProgress?>(null) }
    LaunchedEffect(tail) {
        var revision = 0uL
        while (isActive && current()) {
            val next = try {
                withContext(Dispatchers.Default) { tail.sample(revision) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                break // No observation after a closed native handle; runOnce owns the result.
            }
            if (!isActive || !current()) break
            if (next != null && next.revision > revision) {
                revision = next.revision
                snapshot = next
            }
            delay(400)
        }
    }
    val currentSnapshot = snapshot?.takeIf { current() }
    val visible = selectConsoleLiveStreams(currentSnapshot?.stdout.orEmpty(),currentSnapshot?.stderr.orEmpty(),stream)
    val stdout = remember(visible.stdout) { outputChunks(visible.stdout) }
    val stderr = remember(visible.stderr) { outputChunks(visible.stderr) }
    ScreenScaffold(s(R.string.console_live_title),name,leave,scroll = false,actions = {
        BottomActions(s(R.string.execution_leave),leave)
    }) {
        Text(s(R.string.console_live_no_input),style = Body,color = Muted)
        Spacer(Modifier.height(8.dp))
        SegmentedTabs(
            listOf(s(R.string.console_live_all),s(R.string.console_live_stdout),s(R.string.console_live_stderr)),
            stream.ordinal,
        ) { index -> if (current()) stream = ConsoleLiveStream.entries[index] }
        Spacer(Modifier.height(8.dp))
        key(stream) {
            LazyColumn(Modifier.fillMaxSize()) {
                if (currentSnapshot?.truncated == true) item {
                    WorkspaceNotice(s(R.string.execution_limit),s(R.string.console_live_tail_limit))
                }
                visible.empty?.let { blank ->
                    item {
                        WorkspaceNotice(s(when (blank) {
                            ConsoleLiveEmpty.Waiting -> R.string.console_live_pending
                            ConsoleLiveEmpty.NoStdout -> R.string.console_live_stdout_pending
                            ConsoleLiveEmpty.NoStderr -> R.string.console_live_stderr_pending
                        }),s(R.string.console_live_leave_hint))
                    }
                }
                if (stdout.isNotEmpty()) {
                    item { SectionHeader(s(R.string.execution_stdout)) }
                    consoleTailChunks(stdout)
                }
                if (stderr.isNotEmpty()) {
                    item { SectionHeader(s(R.string.execution_stderr)) }
                    consoleTailChunks(stderr,error = true)
                }
            }
        }
    }
}

private fun LazyListScope.consoleTailChunks(chunks: List<String>, error: Boolean = false) {
    itemsIndexed(chunks) { index, value ->
        Text(readableOutput(if (index == chunks.lastIndex) value else value.removeSuffix("\n")),
            Modifier.fillMaxWidth().background(Inset).padding(horizontal = 12.dp,vertical = 5.dp),
            style = Mono,color = if (error) Red else Muted)
    }
}
