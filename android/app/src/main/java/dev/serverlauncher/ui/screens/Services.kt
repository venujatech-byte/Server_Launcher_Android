package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.*

internal fun serviceTone(state: String) = when (state) {
    "active" -> Tone.Good
    "failed" -> Tone.Danger
    "inactive" -> Tone.Quiet
    else -> Tone.Warn
}

@Composable
fun Services(a: Actions, name: String) {
    val target = if (a.deviceWorkspace) name else s(R.string.workspace_ssh, name)
    var user by rememberSaveable(a.workspace) { mutableStateOf(false) }
    var installed by rememberSaveable(a.workspace) { mutableStateOf(false) }
    var selected by rememberSaveable(a.workspace) { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var query by remember(user, installed) { mutableStateOf("") }
    var filter by remember(user, installed) { mutableStateOf<ServiceState?>(null) }
    var creating by remember { mutableStateOf(false) }
    if (creating) {
        CreateUserUnit(a, target) { creating = false; refresh++ }
        return
    }
    selected?.let { unit ->
        UnitDetail(a, target, user, unit) { selected = null; refresh++ }
        return
    }
    // One read for the visible scope and inventory. File enablement never implies runtime status.
    val scope = user
    val loaded = if (installed) null else remoteRead(a, user, refresh) { it.units(scope) }
    val files = if (installed) remoteRead(a, user, refresh) { it.installedUnits(scope) } else null
    val units = loaded?.value.orEmpty()
    val groups = remember(units) { units.groupingBy { serviceState(it.active,it.substate) }.eachCount() }
    val visible = remember(units, query, filter) {
        val term = query.trim()
        if (term.isEmpty() && filter == null) units else units.filter {
            (filter == null || serviceState(it.active,it.substate) == filter) &&
                (it.name.contains(term, true) || it.description.contains(term, true) ||
                it.substate.contains(term, true))
        }
    }
    val fileRows = remember(files?.value, query) {
        val entries = files?.value.orEmpty()
        val term = query.trim()
        if (term.isEmpty()) entries else entries.filter { it.name.contains(term, true) || it.state.contains(term, true) }
    }
    ScreenScaffold(s(R.string.service_title),target,a.back,scroll = false,trailing = {
        Row {
            if (user && !a.preview) IconButton({ creating = true }) {
                Glyph(R.drawable.ic_plus,description = s(R.string.unit_create))
            }
            IconButton({ refresh++ },enabled = a.verifiedSession != null) {
                Glyph(R.drawable.ic_refresh_cw,description = s(R.string.refresh))
            }
        }
    }) {
        SegmentedTabs(listOf(s(R.string.service_system),s(R.string.service_user)),if (user) 1 else 0) {
            user = it == 1
        }
        Spacer(Modifier.height(6.dp))
        SegmentedTabs(listOf(s(R.string.service_runtime),s(R.string.service_installed)),if (installed) 1 else 0) {
            installed = it == 1
        }
        val state = files ?: checkNotNull(loaded)
        RemoteReadStatus(a,state)
        ServiceManagerCheck(a,user)
        if (state.value != null) {
            ProjectSearch(query,s(R.string.service_find)) { if (it.length <= 120) query = it }
            Spacer(Modifier.height(6.dp))
        }
        if (files?.value != null) SectionHeader(s(R.string.service_files_count,fileRows.size))
        if (loaded?.value != null) {
            ServiceCounts(groups,filter) { filter = if (filter == it) null else it }
            SectionHeader(s(R.string.service_loaded),if (filter == null) null else s(R.string.service_show_all)) {
                filter = null
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (files?.value != null) {
                item {
                    WorkspaceNotice(s(if (fileRows.isEmpty()) R.string.service_empty else R.string.service_startup),
                        s(R.string.service_installed_hint))
                }
                items(fileRows) { file -> InstalledServiceRow(file) { selected = it } }
            }
            if (loaded?.value != null) {
                if (visible.isEmpty()) item { WorkspaceNotice(s(R.string.service_empty),s(R.string.service_loaded_hint)) }
                items(visible) { item ->
                    Card(radius = 16) {
                        val tone = serviceTone(item.active)
                        ListRow(R.drawable.ic_settings,item.name,readableOutput(item.description.ifBlank { item.substate }),
                            tone,{ selected = item.name }) { StatusChip(readableOutput(item.active),tone) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ServiceCounts(counts: Map<ServiceState?,Int>, filter: ServiceState?, toggle: (ServiceState) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (state in ServiceState.entries) {
            val title = when (state) {
                ServiceState.Running -> R.string.service_running
                ServiceState.Failed -> R.string.service_failed
                ServiceState.Stopped -> R.string.service_stopped
            }
            val color = when (state) {
                ServiceState.Running -> Green
                ServiceState.Failed -> Red
                ServiceState.Stopped -> Ink
            }
            val selected = state == filter
            Card(Modifier.weight(1f).selectable(selected,role = Role.RadioButton) { toggle(state) },
                color = if (selected) Segment else SurfaceColor,radius = 16) {
                Column(Modifier.heightIn(min = 60.dp).padding(horizontal = 10.dp,vertical = 6.dp),
                    verticalArrangement = Arrangement.SpaceBetween) {
                    Text(s(title),style = Small,color = Muted)
                    Text(s(R.string.service_count,counts[state] ?: 0),style = Section,color = color)
                }
            }
        }
    }
}

@Composable
internal fun InstalledServiceRow(file: InstalledUnit, select: (String) -> Unit) {
    val template = file.name.endsWith("@.service")
    val note = when {
        template -> s(R.string.service_template, file.state)
        file.preset == null -> s(R.string.service_enablement, file.state)
        else -> s(R.string.service_preset, file.state, file.preset.orEmpty())
    }
    Card(radius = 16) {
        ListRow(R.drawable.ic_file_text, file.name, note, if (template) Tone.Quiet else Tone.Info,
            if (template) null else ({ select(file.name) }))
    }
}
