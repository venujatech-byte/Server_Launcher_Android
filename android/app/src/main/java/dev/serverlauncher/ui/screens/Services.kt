package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.IconButton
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
    var filter by remember(user, installed) { mutableStateOf(ServiceState.All) }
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
    val groups = remember(units) { units.groupingBy { it.active }.eachCount() }
    val visible = remember(units, query, filter) {
        val term = query.trim()
        if (term.isEmpty() && filter == ServiceState.All) units else units.filter {
            filter.accepts(it.active) && (it.name.contains(term, true) || it.description.contains(term, true) ||
                it.substate.contains(term, true))
        }
    }
    val fileRows = remember(files?.value, query) {
        val entries = files?.value.orEmpty()
        val term = query.trim()
        if (term.isEmpty()) entries else entries.filter { it.name.contains(term, true) || it.state.contains(term, true) }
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
                }
                Spacer(Modifier.height(8.dp))
                SegmentedTabs(listOf(s(R.string.service_runtime), s(R.string.service_installed)), if (installed) 1 else 0) {
                    installed = it == 1
                }
                Spacer(Modifier.height(14.dp))
                val state = files ?: checkNotNull(loaded)
                RemoteReadStatus(a, state)
                ServiceManagerCheck(a, user)
                DesktopServiceLinks(a)
                if (state.value != null) ProjectSearch(query, s(R.string.service_find)) {
                    if (it.length <= 120) query = it
                }
            }
            if (files?.value != null) {
                item {
                    SectionHeader(s(R.string.service_files_count, fileRows.size))
                    WorkspaceNotice(s(if (fileRows.isEmpty()) R.string.service_empty else R.string.service_startup),
                        s(R.string.service_installed_hint))
                }
                items(fileRows) { file -> InstalledServiceRow(file) { selected = it } }
            }
            if (loaded?.value != null) {
                item {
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
