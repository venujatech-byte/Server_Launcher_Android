package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.*

private fun serviceTone(state: String) = when (state) {
    "active" -> Tone.Good
    "failed" -> Tone.Danger
    "inactive" -> Tone.Quiet
    else -> Tone.Warn
}

@Composable
fun Services(a: Actions, name: String) {
    val target = if (a.deviceWorkspace) name else s(R.string.workspace_ssh, name)
    var user by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable(a.workspace) { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(ServiceState.All) }
    var creating by remember { mutableStateOf(false) }
    if (creating) {
        CreateUserUnit(a, target) { creating = false; refresh++ }
        return
    }
    selected?.let { unit ->
        UnitDetail(a, target, user, unit) { selected = null; refresh++ }
        return
    }
    val state = remoteRead(a, user, refresh) { it.units(user) }
    val units = state.value.orEmpty()
    val groups = remember(units) { units.groupingBy { it.active }.eachCount() }
    val visible = remember(units, query, filter) {
        val term = query.trim()
        units.filter {
            filter.accepts(it.active) && (it.name.contains(term, true) || it.description.contains(term, true) ||
                it.substate.contains(term, true))
        }
    }
    ScreenScaffold(s(R.string.service_title), target, a.back, scroll = false, actions = {
        if (user && !a.preview) BottomActions(s(R.string.unit_create), { creating = true }, icon = R.drawable.ic_plus)
    }, trailing = {
        IconButton({ refresh++ }, enabled = a.verifiedSession != null) {
            Glyph(R.drawable.ic_refresh_cw, description = s(R.string.refresh))
        }
    }) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            item {
                SegmentedTabs(listOf(s(R.string.service_system), s(R.string.service_user)), if (user) 1 else 0) {
                    user = it == 1
                    filter = ServiceState.All
                    query = ""
                }
                Spacer(Modifier.height(14.dp))
                RemoteReadStatus(a, state)
            }
            if (state.value != null) {
                item {
                    ProjectSearch(query, s(R.string.service_find)) { query = it }
                    Spacer(Modifier.height(14.dp))
                    SegmentedTabs(listOf(s(R.string.service_all_count, units.size),
                        s(R.string.service_active_count, groups["active"] ?: 0),
                        s(R.string.service_failed_count, groups["failed"] ?: 0),
                        s(R.string.service_idle_count, groups["inactive"] ?: 0)),
                        filter.ordinal) { filter = ServiceState.entries[it] }
                    SectionHeader(s(R.string.service_loaded))
                    if (visible.isEmpty()) WorkspaceNotice(s(R.string.service_empty), s(R.string.service_loaded_hint))
                }
                items(visible) { item ->
                    Card(radius = 16) {
                        val tone = serviceTone(item.active)
                        ListRow(R.drawable.ic_settings, item.name, readableOutput(item.description.ifBlank { item.substate }),
                            tone, { selected = item.name }) { StatusChip(readableOutput(item.active), tone) }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnitDetail(a: Actions, target: String, user: Boolean, unit: String, back: () -> Unit) {
    var tab by rememberSaveable(user, unit) { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var review by remember { mutableStateOf<WorkRequest?>(null) }
    var output by remember { mutableStateOf<ExecutionOutput?>(null) }
    output?.let { result ->
        ExecutionResult(target, result) { output = null; refresh++ }
        return
    }
    review?.let { request ->
        WorkReview(a, target, request) { output = it; review = null }
        return
    }
    BackHandler { back() }
    val view = UnitView.entries[tab]
    val scope = s(if (user) R.string.service_user else R.string.service_system)
    ScreenScaffold(unit, "$target · $scope", back, scroll = false, trailing = {
        IconButton({ refresh++ }) { Glyph(R.drawable.ic_refresh_cw, description = s(R.string.refresh)) }
    }) {
        val labels = listOf(s(R.string.service_status), s(R.string.service_files),
            s(R.string.service_links), s(R.string.service_journal))
        val selector: @Composable () -> Unit = {
            SegmentedTabs(labels, tab) { tab = it }
            Spacer(Modifier.height(14.dp))
        }
        if (view == UnitView.JOURNAL) {
            ServiceJournal(a, user, unit, refresh, selector)
        } else {
            val state = remoteRead(a, Triple(user, unit, view), refresh) { it.unitDetails(user, unit, view) }
            val fields = remember(state.value) { serviceFields(state.value.orEmpty()) }
            LazyColumn(Modifier.fillMaxSize()) {
                item { selector(); RemoteReadStatus(a, state) }
                if (state.value != null) {
                    when (view) {
                        UnitView.STATUS -> item {
                            UnitStatus(unit, fields) { action ->
                                review = remoteRequest(a, ActivityKind.Service, R.string.execution_unit_warning) {
                                    it.prepareUnit(user, unit, action)
                                }
                            }
                        }
                        UnitView.FILES -> item {
                            WorkspaceNotice(s(R.string.service_paths), s(R.string.service_path_hint))
                            if (fields.isNotEmpty()) KeyValueCard(*fields.toList().toTypedArray())
                            else Text(s(R.string.service_no_paths), style = Body, color = Muted)
                        }
                        UnitView.DEPENDENCIES -> {
                            item { WorkspaceNotice(s(R.string.service_links), s(R.string.service_links_hint)) }
                            fields.forEach { (label, value) ->
                                item { SectionHeader(label) }
                                outputBlocks(outputChunks(value.replace(' ', '\n')))
                            }
                            if (fields.isEmpty()) item { Text(s(R.string.service_no_links), style = Body, color = Muted) }
                        }
                        UnitView.JOURNAL -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun UnitStatus(unit: String, fields: Map<String, String>, request: (UnitAction) -> Unit) {
    val active = fields["ActiveState"].orEmpty()
    val fileState = fields["UnitFileState"].orEmpty()
    val identity = fields["Id"] == unit && fields["LoadState"] == "loaded"
    val status = fields["SubState"].orEmpty()
    val tone = serviceTone(active)
    Card {
        ListRow(R.drawable.ic_settings, unit, fields["Description"].orEmpty(), tone) {
            StatusChip(active.ifEmpty { "–" }, tone)
        }
    }
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StatTile(s(R.string.memory), serviceMemory(fields["MemoryCurrent"]) ?: "–", Modifier.weight(1f))
        StatTile(s(R.string.service_pid), fields["MainPID"]?.takeUnless { it == "0" } ?: "–", Modifier.weight(1f), Blue)
    }
    Spacer(Modifier.height(12.dp))
    KeyValueCard(s(R.string.service_status) to status.ifEmpty { "–" },
        s(R.string.service_load) to (fields["LoadState"] ?: "–"),
        s(R.string.service_startup) to fileState.ifEmpty { "–" },
        s(R.string.service_entered) to (fields["ActiveEnterTimestamp"] ?: "–"),
        s(R.string.service_cpu_time) to (serviceCpu(fields["CPUUsageNSec"]) ?: "–"),
        s(R.string.service_restarts) to (fields["NRestarts"] ?: "–"),
        s(R.string.service_result) to (fields["Result"] ?: "–"))
    Spacer(Modifier.height(12.dp))
    if (!identity) {
        WorkspaceNotice(s(R.string.service_unavailable), s(R.string.service_mismatch), true)
        return
    }
    Rows {
        if (fileState == "enabled" || fileState == "disabled") {
            val enabled = fileState == "enabled"
            ListRow(R.drawable.ic_power, s(if (enabled) R.string.service_disable else R.string.service_enable),
                s(R.string.service_startup_hint), Tone.Warn, {
                    request(if (enabled) UnitAction.DISABLE else UnitAction.ENABLE)
                })
        }
        if (active == "active") {
            ListRow(R.drawable.ic_refresh_cw, s(R.string.service_restart), s(R.string.service_review), Tone.Warn,
                { request(UnitAction.RESTART) })
            ListRow(R.drawable.ic_power, s(R.string.service_stop), s(R.string.service_review), Tone.Danger,
                { request(UnitAction.STOP) })
        } else if (active == "inactive" || active == "failed") {
            ListRow(R.drawable.ic_play, s(R.string.service_start), s(R.string.service_review), Tone.Good,
                { request(UnitAction.START) })
        }
    }
}
