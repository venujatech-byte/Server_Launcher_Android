package dev.serverlauncher.ui.screens

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*
import java.util.Date
import kotlinx.coroutines.*
import uniffi.server_launcher_core.PanelRow
import uniffi.server_launcher_core.RemoteException
import uniffi.server_launcher_core.Session

@Composable
fun SystemMonitor(a: Actions, name: String) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    // Drop readings, history and polling permission when the view loses focus.
    // Nothing sensitive is placed in a saved-state bundle or a persistent cache.
    if (a.covered || lifecycle != Lifecycle.State.RESUMED) return
    val local = a.workspace == "phone" || a.workspace == "termux"
    val host = a.connection?.host
    val config = host?.config
    val session = if (local) null else a.connection?.session
    val target = if (local) s(R.string.monitor_phone) else s(R.string.workspace_ssh, name)
    val verified = config != null && config.id == a.workspace &&
        hasVerifiedRoute(config.strict, config.address, host?.info?.fingerprint)
    if (a.preview || !local && (session == null || !verified)) {
        ScreenScaffold(s(R.string.sensors), target, a.back) {
            if (local) InfoBanner(Tone.Info, s(R.string.monitor_scope), s(R.string.monitor_phone_hint))
            else Rows {
                ListRow(R.drawable.ic_shield, s(R.string.monitor_connect), s(R.string.monitor_secure),
                    Tone.Warn, { a.go(Page.Overview) })
            }
        }
        return
    }
    key(a.workspace, session) {
        var page by remember { mutableStateOf(MonitorPage.Sensors) }
        var origin by remember { mutableStateOf(MonitorPage.Processes) }
        var process by remember { mutableStateOf<PanelRow?>(null) }
        val filters = remember { MonitorFilters() }
        fun back() {
            when {
                page.processDetail -> { page = origin; process = null }
                page == MonitorPage.Disk || page == MonitorPage.WholeDisks -> page = MonitorPage.Storage
                page != MonitorPage.Sensors -> page = MonitorPage.Sensors
                else -> a.back()
            }
        }
        BackHandler(page != MonitorPage.Sensors, ::back)
        key(page, process?.id) {
            val activeFilters = if (page.processList) filters else remember { MonitorFilters() }
            MonitorPanel(a, target, local, session, page, process, activeFilters, ::back,
                overview = { a.go(Page.Overview) },
                open = { next ->
                    if (next.processList) {
                        filters.query = ""
                        filters.sort = if (next == MonitorPage.Top) MonitorSort.Cpu else MonitorSort.Pid
                    }
                    page = next
                }, inspect = {
                    origin = page
                    process = it
                    page = MonitorPage.Process
                })
        }
    }
}

private class MonitorFilters {
    var query by mutableStateOf("")
    var sort by mutableStateOf(MonitorSort.Cpu)
    var alertsOnly by mutableStateOf(false)
}

private class Observation {
    var snapshot by mutableStateOf<MonitorSnapshot?>(null)
    var chart by mutableStateOf(MonitorLine(""))
    var busy by mutableStateOf(true)
    var updated by mutableStateOf("")
    var seconds by mutableIntStateOf(0)
    var error by mutableIntStateOf(0)
    var revision by mutableIntStateOf(0)
    var requested by mutableStateOf(true)

    fun request(interval: Int = 0, run: Boolean = true) {
        seconds = interval
        busy = run
        requested = run
        revision++
    }
}

@Composable
private fun observe(local: Boolean, session: Session?, page: MonitorPage, pid: String?): Observation {
    val state = remember { Observation() }
    val context = LocalContext.current.applicationContext
    val version = state.revision
    LaunchedEffect(version) {
        if (!state.requested) return@LaunchedEffect
        state.error = 0
        try {
            collectMonitor(page, state.seconds, read = {
                state.busy = true
                withContext(Dispatchers.IO) {
                    if (local) readPhoneMonitor(context, page)
                    else readRemoteMonitor(requireNotNull(session), page, pid)
                }
            }, publish = { result ->
                if (version == state.revision) {
                    state.snapshot = result
                    state.chart = result.highlights.firstOrNull()?.let(state.chart::append) ?: MonitorLine("")
                    state.updated = DateFormat.getTimeFormat(context).format(Date())
                    state.busy = false
                }
            })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (version == state.revision) {
                state.snapshot = null
                state.chart = MonitorLine("")
                state.updated = ""
                state.error = when {
                    page.processDetail -> R.string.monitor_process_error
                    page == MonitorPage.WholeDisks && error is RemoteException.Failed ->
                        R.string.monitor_whole_disks_unavailable
                    error is RemoteException -> error.messageId()
                    else -> R.string.monitor_error_hint
                }
            }
        } finally {
            if (version == state.revision) {
                state.busy = false
                state.seconds = 0
            }
        }
    }
    return state
}

@Composable
private fun MonitorPanel(
    a: Actions, target: String, local: Boolean, session: Session?, page: MonitorPage, process: PanelRow?,
    filters: MonitorFilters, back: () -> Unit, overview: () -> Unit,
    open: (MonitorPage) -> Unit, inspect: (PanelRow) -> Unit,
) {
    val state = observe(local, session, page, process?.id)
    var expanded by remember { mutableStateOf<PanelRow?>(null) }
    var logicalCpu by remember { mutableStateOf(false) }
    if (logicalCpu) {
        LogicalCpuUsage(a, target) { logicalCpu = false }
        return
    }
    val selected = expanded
    if (selected != null) {
        MonitorReading(target, selected) { expanded = null }
        return
    }
    val rows = state.snapshot?.rows.orEmpty()
    val query = filters.query
    val sort = filters.sort
    val alerts = filters.alertsOnly
    val visible by produceState(emptyList<PanelRow>(), rows, query, sort, alerts) {
        value = withContext(Dispatchers.Default) { filterMonitor(page, rows, query, sort, alerts) }
    }
    val dashboard = page == MonitorPage.Sensors
    val title = process?.let { s(R.string.monitor_pid_name, it.id, it.title) } ?: s(page.label)
    ScreenScaffold(title, target, back, trailing = {
        IconButton(onClick = { state.request() }, enabled = !state.busy) {
            Glyph(R.drawable.ic_refresh_cw, if (state.busy) Dim else Blue, description = s(R.string.refresh))
        }
    }, scroll = false) {
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Blue)
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            if (page.processDetail) item {
                val pages = MonitorPage.processPages
                SegmentedTabs(pages.map { s(it.label) }, pages.indexOf(page)) { open(pages[it]) }
            }
            if (!local && page == MonitorPage.Io && process != null) item {
                ProcessIoRate(a, process.id)
            }
            item {
                MonitorStatus(state.busy, state.updated, state.seconds > 0)
            }
            if (state.error != 0) item {
                InfoBanner(Tone.Warn, s(R.string.monitor_error), s(state.error), R.drawable.ic_triangle_alert)
                if (!local) SectionHeader(s(R.string.monitor_connect), s(R.string.monitor_overview), overview)
            }
            val readings = state.snapshot?.highlights.orEmpty()
            if (readings.isNotEmpty()) item {
                MonitorHighlights(readings, state.chart)
            }
            if (dashboard) {
                item { SectionHeader(s(R.string.monitor_highlights, target)) }
                item { MonitorGrid(local, open) }
                if (local) item { Text(s(R.string.monitor_phone_hint), style = Body, color = Muted) }
            }
            if (!local && page == MonitorPage.Cpu && a.verifiedSession != null) item {
                Rows {
                    ListRow(R.drawable.ic_activity, s(R.string.logical_cpu_title),
                        s(R.string.logical_cpu_open_hint), Tone.Info, {
                            state.request(run = false)
                            logicalCpu = true
                        })
                }
            }
            if (page.canPoll()) item {
                MonitorRefresh(state.seconds) { state.request(it, run = it != 0) }
            }
            if (page == MonitorPage.Storage && !local) item {
                Rows {
                    ListRow(R.drawable.ic_database, s(R.string.monitor_whole_disks),
                        s(R.string.monitor_whole_disks_hint), Tone.Good, { open(MonitorPage.WholeDisks) })
                    ListRow(R.drawable.ic_database, s(R.string.monitor_disk_io), s(R.string.monitor_host_disk),
                        Tone.Aqua, { open(MonitorPage.Disk) })
                }
            }
            monitorNote(page, local)?.let { note -> item { Text(s(note), color = Muted, style = Body) } }
            if (state.snapshot?.wholeDisksIncomplete == true) item {
                InfoBanner(Tone.Info, s(R.string.monitor_whole_disks), s(R.string.monitor_whole_disks_partial))
            }
            if (state.snapshot != null && rows.isEmpty() && readings.isEmpty()) item {
                val detail = if (page == MonitorPage.WholeDisks) R.string.monitor_whole_disks_empty else R.string.monitor_no_data
                InfoBanner(Tone.Quiet, s(R.string.monitor_empty), s(detail), R.drawable.ic_info)
            }
            if (rows.isNotEmpty()) {
                if (page.processList || page == MonitorPage.Journal) item {
                    if (page.processList) SegmentedTabs(
                        listOf(s(R.string.monitor_cpu), s(R.string.memory), s(R.string.monitor_pid)),
                        filters.sort.ordinal,
                    ) { filters.sort = MonitorSort.entries[it] }
                    else SegmentedTabs(listOf(s(R.string.monitor_all), s(R.string.monitor_alerts)),
                        if (alerts) 1 else 0) { filters.alertsOnly = it == 1 }
                }
                item {
                    SearchField(query, s(if (page.processList) R.string.monitor_find_process else R.string.monitor_filter),
                        { filters.query = it.take(128) })
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(s(page.label), style = Section, color = Ink, modifier = Modifier.weight(1f))
                        Text(s(R.string.monitor_count, visible.size, rows.size), style = Body, color = Muted)
                    }
                }
                if (visible.isEmpty()) item { Text(s(R.string.monitor_no_matches), style = Body, color = Muted) }
                items(visible) { row ->
                    MonitorRow(row) {
                        if (page.processList) inspect(row)
                        else {
                            state.request(run = false)
                            expanded = row
                        }
                    }
                }
            }
        }
    }
}
