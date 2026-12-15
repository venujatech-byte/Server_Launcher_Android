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

@Composable
fun Servers(a: Actions, name: String, project: String? = null) {
    val initial = a.servers.firstOrNull { a.project(it.port.toInt()) == project }?.port?.toInt()
    val subtitle = if (a.deviceWorkspace) name else s(R.string.workspace_ssh, name)
    var selected by rememberSaveable(a.workspace, project) { mutableStateOf(initial) }
    var editing by rememberSaveable(a.workspace, project) { mutableStateOf(project == a.project(0)) }
    val server = a.servers.firstOrNull { it.port.toInt() == selected }
    val close = { selected = null; editing = false; if (project != null) a.back() }
    if (selected != null && server == null) {
        LaunchedEffect(selected) { close() }
        return
    }
    if (editing) {
        val cancel = { editing = false; if (project == a.project(0)) a.back() }
        BackHandler { cancel() }
        ProjectEditor(a, subtitle, server, cancel) { savedPort ->
            if (savedPort == null) close() else { selected = savedPort; editing = false }
        }
        return
    }
    if (server != null) {
        BackHandler { close() }
        ProjectDetail(a, subtitle, server, close) { editing = true }
        return
    }
    var refresh by remember { mutableIntStateOf(0) }
    val snapshot = projectStatus(a, refresh)
    var query by remember { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val matches = remember(a.servers, query) {
        a.servers.filter { portMatches(it.port.toInt(), query, it.name, it.cwd, it.command) }
    }
    val open = matches.count { snapshot.ports.portState(it.port.toInt()) == PortState.Listening }
    val quiet = matches.count { snapshot.ports.portState(it.port.toInt()) == PortState.Quiet }
    val visible = matches.filter { serverRow ->
        val status = snapshot.ports.portState(serverRow.port.toInt())
        filter == 0 || filter == 1 && status == PortState.Listening || filter == 2 && status == PortState.Quiet
    }
    val create = { selected = null; editing = true }
    ScreenScaffold(s(R.string.project_directory_title), subtitle, a.panel, leading = R.drawable.ic_server,
        trailing = { if (a.servers.isNotEmpty() && !a.preview) IconButton({ refresh++ }, enabled = !snapshot.checking) {
            Glyph(R.drawable.ic_refresh_cw, description = s(R.string.refresh))
        } },
        actions = { BottomActions(s(R.string.add_server), create, icon = R.drawable.ic_plus,
            enabled = a.servers.size < 64) }, scroll = false) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (a.servers.isNotEmpty()) item {
                ProjectSearch(query, s(R.string.project_search)) { query = it }
                Spacer(Modifier.height(14.dp))
                SegmentedTabs(listOf(s(R.string.project_all, matches.size), s(R.string.project_open_count, open),
                    s(R.string.project_quiet_count, quiet)), filter) { filter = it }
            }
            if (a.servers.size >= 64) item { WorkspaceNotice(s(R.string.servers), s(R.string.project_limit)) }
            if (!a.deviceWorkspace && !a.preview && snapshot.ports == null && !snapshot.checking && a.servers.isNotEmpty()) item {
                Rows { ListRow(R.drawable.ic_link, s(R.string.project_ssh_status), s(R.string.connect_first),
                    Tone.Warn, { a.go(Page.Overview) }) }
            }
            when {
                a.servers.isEmpty() -> item { WorkspaceNotice(s(R.string.project_empty), s(R.string.project_empty_detail)) }
                visible.isEmpty() && !snapshot.checking -> item {
                    WorkspaceNotice(s(R.string.project_no_match), s(R.string.project_try_filter))
                }
                else -> {
                    item { Text(s(R.string.project_count, visible.size), style = Section, color = Ink) }
                    items(visible, key = { it.port.toInt() }) { row ->
                        Card(radius = 18) { ProjectRow(row, snapshot) { selected = row.port.toInt() } }
                    }
                }
            }
        }
    }
}
