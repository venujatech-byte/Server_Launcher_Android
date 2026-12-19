package dev.serverlauncher.ui.screens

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
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun OutputSearch(query: String, hint: String, change: (String) -> Unit) {
    ProjectSearch(query, hint) { if (it.length <= 120) change(it) }
}

/** Keep only one snapshot. A change to either input makes old hits unavailable immediately. */
@Composable
internal fun filteredText(text: String, filter: String): String? {
    if (filter.isEmpty() || text.isEmpty()) return text
    return key(text, filter) {
        produceState<String?>(null) {
            delay(120)
            value = withContext(Dispatchers.Default) { filterOutput(text, filter) }
        }.value
    }
}

internal fun LazyListScope.outputBlocks(chunks: List<String>, error: Boolean = false, keyPrefix: String? = null) {
    itemsIndexed(chunks, key = keyPrefix?.let { prefix -> { index: Int, _: String -> "$prefix:$index" } }) { index, chunk ->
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
internal fun ExecutionResult(name: String, result: ExecutionOutput, back: () -> Unit) =
    ExecutionResultWithActions(name,result,back) {}

@Composable
internal fun ExecutionResultWithActions(
    name: String, result: ExecutionOutput, back: () -> Unit, actions: @Composable () -> Unit,
) {
    BackHandler { back() }
    var query by remember(result) { mutableStateOf("") }
    val filter = query.trim()
    val out = filteredText(result.stdout, filter)
    val err = filteredText(result.stderr, filter)
    val stdout = remember(out) { outputChunks(out.orEmpty()) }
    val stderr = remember(err) { outputChunks(err.orEmpty()) }
    val empty = result.stdout.isEmpty() && result.stderr.isEmpty()
    ScreenScaffold(s(R.string.execution_output), name, back, scroll = false, actions = actions) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                val exit = result.exitCode
                val status = when {
                    result.systemServiceQueued -> s(R.string.service_unit_job_queued_label)
                    exit != null -> s(R.string.execution_exit, exit)
                    else -> s(R.string.execution_unknown)
                }
                val tone = when (result.outcome) {
                    ActivityResultCode.Success -> Tone.Good
                    ActivityResultCode.Failed -> Tone.Danger
                    else -> Tone.Warn
                }
                StatusChip(status, tone)
                Spacer(Modifier.height(12.dp))
                if (result.systemServiceQueued)
                    Text(s(R.string.service_unit_job_queued), style = Body, color = Muted)
                else if (result.issue != null || result.exitCode == null)
                    WorkspaceNotice(s(R.string.execution_unknown), result.issue ?: s(R.string.execution_unknown_detail), true)
                if (result.truncated) WorkspaceNotice(s(R.string.execution_limit), s(R.string.execution_limit_detail))
                if (empty && !result.systemServiceQueued) Text(s(R.string.execution_empty), style = Body, color = Dim)
            }
            if (!empty) stickyHeader {
                Column(Modifier.fillMaxWidth().background(Background).padding(vertical = 6.dp)) {
                    OutputSearch(query, s(R.string.execution_search)) { query = it }
                    if (filter.isNotEmpty()) {
                        val label = when {
                            out == null || err == null -> R.string.execution_filtering
                            stdout.isEmpty() && stderr.isEmpty() -> R.string.execution_no_matches
                            else -> R.string.execution_filtered
                        }
                        Text(s(label), Modifier.padding(top = 6.dp), style = Body, color = Muted)
                    }
                }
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
