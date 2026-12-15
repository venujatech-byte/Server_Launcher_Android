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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import uniffi.server_launcher_core.SavedServer

@Composable
fun Servers(a: Actions, name: String, project: String? = null) {
    val initial = a.servers.firstOrNull { a.project(it.port.toInt()) == project }?.port?.toInt()
    val subtitle = if (a.connection == null) name else s(R.string.workspace_ssh, name)
    var selected by rememberSaveable(a.workspace, project) { mutableStateOf(initial) }
    var editing by rememberSaveable(a.workspace, project) { mutableStateOf(project == a.project(0)) }
    val server = a.servers.firstOrNull { it.port.toInt() == selected }
    val close = { selected = null; editing = false }
    if (selected != null && server == null) {
        LaunchedEffect(selected) { close() }
        return
    }
    if (editing) {
        val cancel = { editing = false }
        BackHandler { cancel() }
        ProjectEditor(a, subtitle, server, cancel) { savedPort ->
            selected = savedPort
            editing = false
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
        trailing = { IconButton({ refresh++ }, enabled = !snapshot.checking && a.servers.isNotEmpty()) {
            Glyph(R.drawable.ic_refresh_cw, description = s(R.string.refresh))
        } },
        actions = { BottomActions(s(R.string.add_server), create, icon = R.drawable.ic_plus,
            enabled = a.servers.size < 64) }, scroll = false) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                ProjectSearch(query, s(R.string.project_search)) { query = it }
                Spacer(Modifier.height(14.dp))
                SegmentedTabs(listOf(s(R.string.project_all, matches.size), s(R.string.project_open_count, open),
                    s(R.string.project_quiet_count, quiet)), filter) { filter = it }
            }
            if (a.servers.size >= 64) item { WorkspaceNotice(s(R.string.servers), s(R.string.project_limit)) }
            if (a.connection != null && snapshot.ports == null && !snapshot.checking && a.servers.isNotEmpty()) item {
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

@Composable
private fun ProjectDetail(a: Actions, subtitle: String, server: SavedServer, back: () -> Unit, edit: () -> Unit) {
    var refresh by remember { mutableIntStateOf(0) }
    val snapshot = projectStatus(a, refresh)
    val export = rememberTextExport("application/json", "server-${server.port}.json")
    val local = a.connection == null
    ScreenScaffold(server.name, subtitle, back, trailing = {
        IconButton(edit) { Glyph(R.drawable.ic_settings, description = s(R.string.edit_server)) }
    }, actions = {
        if (local) BottomActions(s(R.string.review_command), { a.review(server.port.toInt()) }, icon = R.drawable.ic_play)
        else BottomActions(s(R.string.project_ssh_status), { a.go(Page.Overview) }, icon = R.drawable.ic_server)
    }) {
        SectionHeader(s(R.string.project_listener), s(R.string.refresh)) { if (!snapshot.checking) refresh++ }
        Card {
            val state = snapshot.ports.portState(server.port.toInt())
            val detail = when {
                snapshot.checking -> R.string.project_checking
                state == PortState.Listening -> R.string.project_listening
                state == PortState.Quiet -> R.string.project_quiet
                else -> R.string.not_checked
            }
            ListRow(R.drawable.ic_network, s(R.string.port_detail, s(R.string.tcp), server.port.toInt()),
                s(detail), if (state == PortState.Listening) Tone.Good else Tone.Quiet,
                if (local) null else ({ a.go(Page.Listeners) }))
        }
        Spacer(Modifier.height(12.dp))
        Text(s(R.string.project_port_note), style = Body, color = Muted)
        Spacer(Modifier.height(16.dp))
        Rows {
            FieldRow(s(R.string.display_name), server.name)
            FieldRow(s(R.string.relative_directory), server.cwd)
            FieldRow(s(R.string.command), server.command, last = true)
        }
        Spacer(Modifier.height(16.dp))
        Rows {
            ListRow(R.drawable.ic_terminal, s(R.string.open_terminal), subtitle, onClick = { a.go(Page.Console) })
            ListRow(R.drawable.ic_file_text, s(R.string.project_export), s(R.string.project_export_hint), Tone.Violet, {
                export(Json.encodeToString(ProjectFile(server.name, server.port.toInt(), server.cwd, server.command)))
            })
        }
    }
}
