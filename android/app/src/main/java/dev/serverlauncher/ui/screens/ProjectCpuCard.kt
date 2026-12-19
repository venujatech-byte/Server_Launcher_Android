package dev.serverlauncher.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.SavedServer

private enum class CpuCaptureState { Ready, Collecting, Finished, Unavailable, Interrupted }
private data class CpuCapture(val state: CpuCaptureState = CpuCaptureState.Ready,
                              val intervals: List<ProjectCpuInterval> = emptyList())
private const val PROJECT_CPU_PAUSE_MS = 5_000L
private const val PROJECT_CPU_READ_MS = 4_100L

/** No reads until Start is tapped. All intervals belong to only this visible project visit. */
@Composable
internal fun ProjectCpuCard(a: Actions, server: SavedServer, projectId: String, refresh: Int) {
    val session = a.verifiedSession ?: return
    if (a.deviceWorkspace || a.covered || a.preview || a.servers.firstOrNull { it.port == server.port } != server) return
    val owner = LocalLifecycleOwner.current
    val entry = owner as? NavBackStackEntry
    val nav = LocalPickerNavigation.current
    val current by rememberUpdatedState(a)
    val vault by VaultLease.owners.state.collectAsState()
    val scope = rememberCoroutineScope()
    val visit = remember(session, owner, a.workspace, server, projectId, refresh, vault.id) { CpuVisit() }
    val windowFocus = reviewWindowFocus(visit) { visit.retire() }
    val route = remember(visit) { FileScope.current(a) }
    val ticket = remember(visit) { vault.id }
    fun owns() = owner.lifecycle.currentState == Lifecycle.State.RESUMED &&
        (nav == null || entry != null && nav.currentBackStackEntry === entry) &&
        windowFocus() && vault.id == ticket && VaultLease.current(ticket) &&
        !current.covered && !current.preview && current.workspace == a.workspace &&
        current.verifiedSession === session && FileScope.current(current) == route &&
        current.servers.firstOrNull { it.port == server.port } == server

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { visit.retire() }
    DisposableEffect(visit) { onDispose { visit.retire() } }
    fun start() {
        if (!owns() || visit.report.state == CpuCaptureState.Collecting) return
        visit.report = CpuCapture(CpuCaptureState.Collecting)
        visit.job = scope.launch {
            val series = ProjectCpuSeries(projectId)
            val cutoff = SystemClock.elapsedRealtime() + PROJECT_CPU_SECONDS * 1_000L
            var attempts = 0
            while (isActive && owns() && attempts < PROJECT_CPU_MAX_READS) {
                val remaining = cutoff - SystemClock.elapsedRealtime()
                if (remaining <= 0) break
                attempts++
                val read = try {
                    withTimeoutOrNull(remaining.coerceAtMost(PROJECT_CPU_READ_MS)) {
                        session.savedProjectCpuSample(server, projectId)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null }
                if (!isActive) return@launch
                if (!owns()) {
                    visit.report = CpuCapture()
                    return@launch
                }
                if (read == null) {
                    if (SystemClock.elapsedRealtime() >= cutoff) break
                    visit.report = CpuCapture(CpuCaptureState.Unavailable)
                    return@launch
                }
                if (SystemClock.elapsedRealtime() >= cutoff) break
                when (series.accept(ProjectCpuReading(read.projectId, read.managerOwner, read.invocationId, read.hostCs, read.cpuNs))) {
                    ProjectCpuStep.Discontinuity -> {
                        visit.report = CpuCapture(CpuCaptureState.Interrupted)
                        return@launch
                    }
                    ProjectCpuStep.Complete -> break
                    else -> visit.report = CpuCapture(CpuCaptureState.Collecting, series.values)
                }
                val left = cutoff - SystemClock.elapsedRealtime()
                if (left <= 0) break
                delay(left.coerceAtMost(PROJECT_CPU_PAUSE_MS))
            }
            if (!isActive || !owns()) {
                if (isActive) visit.report = CpuCapture()
                return@launch
            }
            visit.report = if (series.values.isEmpty()) CpuCapture(CpuCaptureState.Unavailable)
                else CpuCapture(CpuCaptureState.Finished, series.values)
        }
    }

    // Session loss may not change the Kotlin Session object immediately. Never display
    // a previously accepted capture after a native disconnection or owner change.
    LaunchedEffect(visit, visit.report.state != CpuCaptureState.Ready) {
        while (isActive && visit.report.state != CpuCaptureState.Ready && owns()) delay(200)
        if (isActive && visit.report.state != CpuCaptureState.Ready && !owns()) visit.retire()
    }

    Card {
        Column(Modifier.padding(horizontal = 16.dp,vertical = 12.dp),verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(s(R.string.project_cpu_average), Modifier.weight(1f), color = Ink, style = Label)
                TextButton(::start, enabled = owns() && visit.report.state != CpuCaptureState.Collecting) {
                    Text(s(R.string.project_cpu_measure))
                }
            }
            val intervals = visit.report.intervals
            intervals.lastOrNull()?.let { rate ->
                Text(s(R.string.project_cpu_percent,rate.average),color = Ink,style = Title)
            }
            if (intervals.size >= 2) ProjectCpuGraph(intervals)
            Text(s(when (visit.report.state) {
                CpuCaptureState.Ready -> R.string.project_cpu_ready
                CpuCaptureState.Collecting -> R.string.project_cpu_sampling
                CpuCaptureState.Finished -> R.string.project_cpu_captured
                CpuCaptureState.Unavailable -> R.string.project_cpu_unavailable
                CpuCaptureState.Interrupted -> R.string.project_cpu_interrupted
            }),color = Muted,style = Body)
            if (intervals.isNotEmpty()) Text(s(R.string.project_cpu_note), color = Muted, style = Small)
        }
    }
}

private class CpuVisit {
    var job: Job? = null
    var report by mutableStateOf(CpuCapture())

    fun retire() {
        job?.cancel()
        job = null
        report = CpuCapture()
    }
}

@Composable
private fun ProjectCpuGraph(intervals: List<ProjectCpuInterval>) {
    val scale = intervals.maxOf { it.average }.coerceAtLeast(100.0)
    val total = PROJECT_CPU_SECONDS * 100f
    val guide = Muted.copy(alpha = .30f)
    val trace = Blue
    Canvas(Modifier.fillMaxWidth().height(72.dp).testTag("project-cpu-plot")) {
        val edge = 3.dp.toPx()
        val plotHeight = (size.height - 2 * edge).coerceAtLeast(0f)
        fun y(value: Double) = edge + plotHeight * (1f - (value / scale).toFloat().coerceIn(0f,1f))
        val stroke = 2.dp.toPx()
        drawLine(guide, Offset(0f,y(100.0)), Offset(size.width,y(100.0)), stroke / 2)
        var previous: ProjectCpuInterval? = null
        for (point in intervals) {
            val from = size.width * (point.fromCs / total)
            val to = size.width * (point.toCs / total)
            val yy = y(point.average)
            drawLine(trace, Offset(from,yy), Offset(to,yy), stroke)
            previous?.takeIf { it.toCs == point.fromCs }?.let { drawLine(trace,Offset(from,y(it.average)),Offset(from,yy),stroke) }
            previous = point
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(s(R.string.project_cpu_from),color = Muted,style = Small)
        Text(s(R.string.project_cpu_to),color = Muted,style = Small)
    }
}
