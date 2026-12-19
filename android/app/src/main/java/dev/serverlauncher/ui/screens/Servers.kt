package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.server_launcher_core.SavedServer
import uniffi.server_launcher_core.projectIds
import uniffi.server_launcher_core.readNotebook

@Composable
private fun projectGroups(a: Actions, refresh: Int): Map<UShort, String>? {
    if (a.preview || a.covered || a.servers.isEmpty()) return emptyMap()
    return key(a.workspace, a.servers, refresh) {
        produceState<Map<UShort, String>?>(emptyMap()) {
            value = withContext(Dispatchers.IO) {
                try {
                    val book = ProjectBook.decode(readNotebook(a.workspace, "projects"))
                    if (book.entries.values.none { it.group.isNotEmpty() }) emptyMap()
                    else book.groups(projectIds(a.workspace))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) { null }
            }
        }.value
    }
}

@Composable
fun Servers(a: Actions, name: String, project: String? = null, samples: Samples? = null) {
    val preview = samples?.takeIf { a.preview }
    val servers = remember(a.servers, preview) {
        preview?.servers?.map { SavedServer(it.name, it.port.toUShort(), it.directory, it.command) } ?: a.servers
    }
    val initial = servers.firstOrNull { a.project(it.port.toInt()) == project }?.port?.toInt()
    val subtitle = if (a.deviceWorkspace) name else s(R.string.workspace_ssh, name)
    var selected by rememberSaveable(a.workspace, project) { mutableStateOf(initial) }
    var editing by rememberSaveable(a.workspace, project) { mutableStateOf(project == a.project(0)) }
    val server = servers.firstOrNull { it.port.toInt() == selected }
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
        ProjectDetail(a, subtitle, server, close, preview) { editing = true }
        return
    }
    var refresh by remember { mutableIntStateOf(0) }
    val snapshot = projectStatus(a, refresh, preview)
    val groups = projectGroups(a, refresh)
    var query by remember { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val matches = remember(servers, groups, query) {
        servers.filter { portMatches(it.port.toInt(), query, it.name, it.cwd, it.command, groups?.get(it.port).orEmpty()) }
    }
    val ports = snapshot.ports
    val listening = remember(matches,ports) { ports?.let { found -> matches.count { it.port.toInt() in found } } }
    val visible = remember(matches,ports,filter) {
        if (filter == 0) matches else matches.filter { serverRow ->
            val status = ports.portState(serverRow.port.toInt())
            if (filter == 1) status == PortState.Listening else status == PortState.Quiet
        }
    }
    val sections = remember(visible, groups) { visible.groupBy { groups?.get(it.port) } }
    val create = { selected = null; editing = true }
    ScreenScaffold(s(R.string.project_directory_title), subtitle, a.panel, leading = R.drawable.ic_server,
        trailing = { if (servers.isNotEmpty() && !a.preview) IconButton({ refresh++ }, enabled = !snapshot.checking) {
            Glyph(R.drawable.ic_refresh_cw, description = s(R.string.refresh))
        } },
        actions = { BottomActions(s(R.string.add_server), create, icon = R.drawable.ic_plus,
            enabled = servers.size < 64) }, scroll = false) {
        if (servers.isNotEmpty()) {
            ProjectSearch(query,s(R.string.project_search)) { query = it }
            Spacer(Modifier.height(10.dp))
            SegmentedTabs(listOf(s(R.string.project_all,matches.size),
                if (listening == null) s(R.string.project_listening) else s(R.string.project_open_count,listening),
                if (listening == null) s(R.string.project_quiet)
                else s(R.string.project_directory_no_listener_count,matches.size - listening)),
                filter) { filter = it }
            Spacer(Modifier.height(10.dp))
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (servers.size >= 64) item { WorkspaceNotice(s(R.string.servers), s(R.string.project_limit)) }
            if (groups == null) item {
                WorkspaceNotice(s(R.string.project_options), s(R.string.project_groups_unavailable), true)
            }
            if (!a.deviceWorkspace && !a.preview && a.verifiedSession == null && servers.isNotEmpty()) item {
                Rows { ListRow(R.drawable.ic_link, s(R.string.project_ssh_status), s(R.string.connect_first),
                    Tone.Warn, { a.go(Page.Overview) }) }
            }
            if (snapshot.readFailed) item {
                WorkspaceNotice(s(R.string.project_ports_unavailable),s(R.string.project_ports_retry),true)
            }
            when {
                servers.isEmpty() -> item { WorkspaceNotice(s(R.string.project_empty), s(R.string.project_empty_detail)) }
                visible.isEmpty() && !snapshot.checking -> item {
                    if (projectFilterNeedsListenerReport(filter != 0,matches.isNotEmpty(),ports)) {
                        // Until a listener snapshot exists, a matching saved server is unknown,
                        // not stopped or absent. All shows it without probing or signing in.
                        Rows { ListRow(R.drawable.ic_server,s(R.string.project_show_saved),
                            s(R.string.project_filter_needs_report),Tone.Info,{ filter = 0 }) }
                    } else WorkspaceNotice(s(R.string.project_no_match),s(R.string.project_try_filter))
                }
                else -> {
                    for ((group,rows) in sections) {
                        item {
                            SectionHeader(group ?: if (groups.isNullOrEmpty()) s(R.string.project_count,rows.size)
                                else s(R.string.project_ungrouped))
                        }
                        itemsIndexed(rows,key = { _,row -> row.port.toInt() }) { index,row ->
                            val top = if (index == 0) 18.dp else 0.dp
                            val bottom = if (index == rows.lastIndex) 18.dp else 0.dp
                            val shape = RoundedCornerShape(topStart = top,topEnd = top,bottomStart = bottom,bottomEnd = bottom)
                            Box(Modifier.fillMaxWidth().clip(shape).background(SurfaceColor)) {
                                ProjectRow(row,snapshot) { selected = row.port.toInt() }
                            }
                        }
                        item { Spacer(Modifier.height(8.dp)) }
                    }
                }
            }
            if (servers.isNotEmpty() && query.isBlank() && filter == 0) item {
                SectionHeader(s(R.string.project_directory_workspace_tools))
                Rows {
                    ListRow(R.drawable.ic_list_tree,s(R.string.console_commands),s(R.string.project_directory_commands_hint),
                        Tone.Info,{ a.go(Page.Commands) })
                    if (!a.deviceWorkspace) ListRow(R.drawable.ic_activity,s(R.string.http),
                        s(R.string.project_directory_http_hint),Tone.Aqua,{ a.go(Page.Http) })
                }
            }
        }
    }
}
