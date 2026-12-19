package dev.serverlauncher.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import uniffi.server_launcher_core.DockerStep
import uniffi.server_launcher_core.dockerBuildSteps

private fun EngineJob.status() = when (result.exitCode) {
    null -> R.string.engine_job_unknown
    0L -> R.string.engine_command_ok
    else -> R.string.engine_command_failed
}

private fun String.stepTone() = when (this) {
    "Done", "Cached" -> Tone.Good
    "Failed" -> Tone.Danger
    "Canceled", "Incomplete" -> Tone.Warn
    else -> Tone.Info
}

private fun Context.copyJobLog(output: String) {
    // Keep below the Binder transaction ceiling; larger logs can still be saved to a file.
    val status = if (output.length <= 100_000 && copySensitive("Docker log", output))
        R.string.engine_copied else R.string.engine_no_copy
    Toast.makeText(this, status, Toast.LENGTH_SHORT).show()
}

/** Share the same sensitive clipboard confirmation and Binder size limit across Docker logs. */
@Composable
internal fun DockerLogCopyDialog(
    text: String, close: () -> Unit, owns: (() -> Boolean)? = null, title: Int = R.string.engine_confirm_copy,
) {
    val context = LocalContext.current
    AlertDialog(onDismissRequest = close,containerColor = SurfaceColor,
        properties = androidx.compose.ui.window.DialogProperties(securePolicy = protectedDialogPolicy),
        title = { Text(s(title)) },
        text = { Text(s(R.string.engine_privacy)) },
        confirmButton = {
            val window = LocalWindowInfo.current
            val view = LocalView.current
            fun authorized() = owns == null ||
                (window.isWindowFocused && view.isAttachedToWindow && view.hasWindowFocus() && owns())
            TextButton({
                if (authorized()) { close(); context.copyJobLog(text) }
            },enabled = owns == null || window.isWindowFocused && owns()) { Text(s(R.string.engine_copy)) }
        },
        dismissButton = { TextButton(close) { Text(s(R.string.back)) } })
}

@Composable
internal fun DockerJobHistory(name: String, jobs: List<EngineJob>, open: (EngineJob) -> Unit,
                              clear: () -> Unit, back: () -> Unit) {
    BackHandler { back() }
    ScreenScaffold(s(R.string.engine_jobs), name, back) {
        WorkspaceNotice(s(R.string.engine_reported), s(R.string.engine_job_scope))
        SectionHeader(s(R.string.engine_jobs), s(R.string.engine_clear_jobs), clear)
        if (jobs.isEmpty()) Text(s(R.string.engine_empty), color = Muted, style = Body)
        else Rows {
            for (job in jobs) {
                val time = DateFormat.getTimeInstance().format(Date(job.finished))
                ListRow(R.drawable.ic_list_tree, s(job.action.label), time + " · " + s(job.status()),
                    if (job.result.exitCode == 0L) Tone.Good else Tone.Warn, { open(job) })
            }
        }
    }
}

private data class ForegroundDockerSteps(val epoch: Any, val rows: List<DockerStep>)

@Composable
private fun dockerStepsEpoch(lifecycle: Lifecycle, owner: Any, live: Boolean): State<Any> {
    val epoch = remember(lifecycle, owner, live) { mutableStateOf(Any()) }
    DisposableEffect(lifecycle, epoch) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_DESTROY) epoch.value = Any()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            epoch.value = Any()
        }
    }
    return epoch
}

@Composable
internal fun DockerJobDetails(
    name: String, job: EngineJob, live: Boolean = false, liveOwner: Any? = null,
    parseSteps: suspend (String, Boolean) -> List<DockerStep> = { text, finished -> dockerBuildSteps(text, finished) },
    reconciliation: (@Composable () -> Unit)? = null,
    back: () -> Unit,
) {
    BackHandler { back() }
    SecureWindow()
    val owner = liveOwner ?: job.finished
    var tab by remember(owner) { mutableIntStateOf(0) }
    val build = job.action == EngineChange.Build
    var raw by remember(owner) { mutableStateOf(!build) }
    var copy by remember { mutableStateOf<String?>(null) }
    var rawFollow by remember(owner, live) { mutableStateOf(DockerBuildRawFollow()) }
    val followingBuildRaw = build && live && tab == 1 && raw
    val visibleJob = if (followingBuildRaw) rawFollow.shown(job) else job
    val rawList = remember(owner, live) { LazyListState() }
    val output = remember(visibleJob) { visibleJob.combined() }
    val save = rememberTextExport("text/plain", "docker-${job.finished}.log")
    // Raw owns only captured text. Give each visible parse a fresh holder, so
    // a canceled native parse cannot replace another snapshot or show old counts.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val epoch = dockerStepsEpoch(lifecycle, owner, live)
    val stepTranscript = if (build && (tab == 0 || !raw)) remember(job, live) {
        job.buildStepTranscript(live)
    } else ""
    val steps = if (stepTranscript.isNotBlank()) {
        key(stepTranscript, live, owner, lifecycle, parseSteps) {
            produceState<ForegroundDockerSteps?>(null) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    val started = epoch.value
                    try {
                        val rows = withContext(Dispatchers.Default) { parseSteps(stepTranscript, !live) }
                        if (epoch.value === started && lifecycle.currentState == Lifecycle.State.RESUMED)
                            value = ForegroundDockerSteps(started, rows)
                        awaitCancellation()
                    } finally { value = null }
                }
            }.value?.takeIf { it.epoch === epoch.value }?.rows
        }
    } else emptyList()
    // This branch owns exactly one prior snapshot. Leaving Steps, changing
    // owner/parser, pausing, or completing the job retires it; counts/export
    // never use it. Keep the accepted row references rather than copying logs.
    val previous = if (live && liveOwner != null && tab == 1 && !raw && output.isNotBlank()) {
        val stamp = epoch.value
        var accepted by remember(owner, parseSteps, stamp) {
            mutableStateOf<List<DockerStep>?>(null, referentialEqualityPolicy())
        }
        if (steps != null && lifecycle.currentState == Lifecycle.State.RESUMED) SideEffect {
            if (epoch.value === stamp && lifecycle.currentState == Lifecycle.State.RESUMED) accepted = steps
        }
        accepted?.takeIf { it.isNotEmpty() && steps == null && lifecycle.currentState == Lifecycle.State.RESUMED }
    } else null
    val counts = if (build && tab == 0) remember(steps) { steps?.let(::summarizeSteps) } else null
    val expanded = remember(owner, live) { mutableStateMapOf<String, Boolean>() }
    val snapshot = copy
    if (snapshot != null) DockerLogCopyDialog(snapshot,close = { copy = null })
    ScreenScaffold(s(job.action.label), name, back, scroll = false) {
        if (live) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusChip(s(R.string.engine_job_waiting), Tone.Info)
                Spacer(Modifier.weight(1f))
                TextButton(back) { Text(s(R.string.execution_leave)) }
            }
            Text(s(R.string.engine_stop_watching_hint), style = Small, color = Muted,
                modifier = Modifier.padding(bottom = 8.dp))
        }
        SegmentedTabs(listOf(s(R.string.engine_job_summary), s(R.string.engine_job_logs)), tab) { tab = it }
        if (tab == 0) {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 14.dp)) {
                if (!live) item {
                    val outcome = job.result.exitCode
                    StatusChip(s(job.status()), when (outcome) {
                        null -> Tone.Warn; 0L -> Tone.Good; else -> Tone.Danger
                    })
                    if (outcome == null) {
                        Text(s(R.string.engine_retry_safely), Modifier.padding(vertical = 10.dp),
                            style = Body, color = Orange)
                        if (job.length > 0) TextButton({ raw = true; tab = 1 }) {
                            Text(s(R.string.engine_open_partial_log))
                        }
                    }
                }
                if (!live && job.uncertainImageTag != null && reconciliation != null) item { reconciliation() }
                if (build) item {
                    val total = counts
                    when {
                        total == null -> Text(s(R.string.engine_build_parse), color = Muted, style = Body)
                        total.total == 0 -> Text(s(if (live) R.string.engine_waiting_output else R.string.engine_build_empty), color = Muted, style = Body)
                        else -> Card {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(s(R.string.engine_progress, total.completed, total.total), color = Ink, style = Section)
                                Box(Modifier.fillMaxWidth().height(7.dp).background(Neutral, CircleShape)) {
                                    Box(Modifier.fillMaxHeight().fillMaxWidth(total.completed.toFloat() / total.total)
                                        .background(Green, CircleShape))
                                }
                                Text(s(R.string.engine_cached, total.cached, total.failed, total.unfinished),
                                    style = Body, color = Muted)
                            }
                        }
                    }
                }
                if (!live) item {
                    val time = if (job.result.exitCode == null) R.string.engine_receipt_time else R.string.engine_job_end
                    KeyValueCard(s(time) to DateFormat.getDateTimeInstance().format(Date(job.finished)),
                        s(R.string.engine_outcome) to (job.result.exitCode?.let { s(R.string.execution_exit, it) }
                            ?: s(R.string.execution_unknown)))
                }
                if (job.result.truncated) item {
                    WorkspaceNotice(s(R.string.execution_limit), s(R.string.execution_limit_detail))
                }
                if (job.result.stdout.isNotEmpty() && job.result.stderr.isNotEmpty()) item {
                    Text(s(R.string.engine_output_order), style = Body, color = Dim)
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (build) {
                    JobButton(s(R.string.engine_steps), !raw) { raw = false }
                    JobButton(s(R.string.engine_raw), raw) { raw = true }
                }
                Spacer(Modifier.weight(if (build) 0.08f else 1f))
                JobButton(s(R.string.engine_copy), false, output.isNotEmpty()) { copy = output }
                JobButton(s(R.string.engine_save_log), false, output.isNotEmpty()) { save(output) }
            }
            if (visibleJob.result.truncated) Text(s(R.string.execution_limit), color = Orange, style = Small)
            val chunks = remember(raw, output) { if (raw) outputChunks(output) else emptyList() }
            val visibleSteps = steps ?: previous
            if (previous != null) Text(s(R.string.engine_steps_previous), color = Muted, style = Small)
            if (followingBuildRaw) {
                DockerBuildRawOutput(rawList, visibleJob, chunks, rawFollow.enabled,
                    ownsFollow = { live && tab == 1 && raw && rawFollow.enabled },
                    pause = { rawFollow = rawFollow.pause(visibleJob) },
                    toggle = { rawFollow = if (it) rawFollow.resume() else rawFollow.pause(visibleJob) })
            } else key(raw, owner) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    when {
                        output.isEmpty() -> item { Text(s(if (live) R.string.engine_waiting_output else R.string.execution_empty), color = Dim, style = Body) }
                        raw -> outputBlocks(chunks)
                        visibleSteps == null -> item { Text(s(R.string.engine_build_parse), color = Muted, style = Body) }
                        visibleSteps.isEmpty() -> item { Text(s(if (live) R.string.engine_waiting_output else R.string.engine_build_empty), color = Muted, style = Body) }
                        else -> stepGroups(visibleSteps, expanded)
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.JobButton(label: String, selected: Boolean, enabled: Boolean = true, hit: () -> Unit) {
    TextButton(hit, Modifier.weight(1f).background(if (selected) Selected else Background, CircleShape),
        enabled = enabled, contentPadding = PaddingValues(2.dp)) {
        Text(label, textAlign = TextAlign.Center, color = if (selected) Blue else if (enabled) Ink else Dim,
            style = Small)
    }
}

private fun LazyListScope.stepGroups(steps: List<DockerStep>, expanded: MutableMap<String, Boolean>) {
    for ((group, rows) in steps.groupBy { it.group }) {
        item(key = "docker-group:$group") { SectionHeader(group) }
        for (step in rows) {
            val open = expanded[step.id] == true
            item(key = "docker-step:${step.id}") {
                val label = s(if (open) R.string.engine_collapse_step else R.string.engine_expand_step)
                Card(Modifier.clickable(role = Role.Button,onClickLabel = label) { expanded[step.id] = !open }, radius = 10) {
                    Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Glyph(if (open) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right, Dim, 15)
                        Text((step.number + " " + readableOutput(step.title)).trim(), Modifier.weight(1f), color = Ink,
                            style = Mono, maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                        if (step.elapsed.isNotBlank()) Text(step.elapsed, color = Dim, style = Small)
                        StatusChip(step.state, step.state.stepTone(), false)
                    }
                }
            }
            if (open) {
                if (step.output.isEmpty()) item(key = "docker-log:${step.id}:empty") {
                    Text(s(R.string.engine_step_no_lines),Modifier.fillMaxWidth().background(Inset).padding(14.dp),
                        style = Body,color = Muted)
                } else outputBlocks(outputChunks(step.output), keyPrefix = "docker-log:${step.id}")
            }
        }
    }
}
