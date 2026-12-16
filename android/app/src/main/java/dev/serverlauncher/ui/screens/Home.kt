package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.rememberMetrics
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

data class Server(val name: String, val kind: String, val port: Int, val running: Boolean, val icon: Int, val command: String, val directory: String)
data class Samples(val cpu: List<Float>, val memory: List<Float>, val servers: List<Server>, val sessions: Int, val jobs: Int, val ports: List<Listener>, val devices: List<Pair<String,String>>, val tcpCount: Int, val udpCount: Int, val managedPorts: Set<Int>)

@Composable
fun Home(a: Actions, host: Host?, name: String, count: Int, samples: Samples?, local: Page) {
    val history = rememberMetrics(a.connection, a.covered, a.preferences.autoConnect)
    val workspaceLabel = s(R.string.workspaces)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 1000.dp).fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)) {
            Row(Modifier.heightIn(min = 76.dp).padding(bottom = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(a.panel, Modifier.offset(x = (-4).dp).semantics { contentDescription = workspaceLabel }) {
                    Badge(R.drawable.ic_server, Tone.Info, 40)
                }
                Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                    Text(s(R.string.app_name), Modifier.semantics { heading() }, style = Title, color = Ink)
                    Text(if (count == 1) s(R.string.one_host) else s(R.string.saved_hosts, count), style = Body, color = Muted)
                }
                IconButton({ a.go(Page.Quick) }) { Glyph(R.drawable.ic_search, size = 24, description = s(R.string.quick_launch)) }
            }
            val summary: @Composable () -> Unit = {
                Card(radius = 24) {
                    ListRow(if (host == null) R.drawable.ic_smartphone else R.drawable.ic_server, name,
                        if (!a.preview && host?.config?.passwordAuth == true && !host.online)
                            s(R.string.ssh_connect_home)
                        else host?.let { s(R.string.ssh_detail, it.os) } ?: s(if (a.workspace == "termux") R.string.runtime_sub else R.string.space),
                        onClick = { a.go(if (host == null) local else Page.Overview) }, large = true) {
                        if (host != null) HostStatus(host) else Glyph(R.drawable.ic_chevron_right, Dim)
                    }
                    if (host != null && (samples != null || history.cpu.isNotEmpty() || history.memory.isNotEmpty())) {
                        Row(Modifier.padding(20.dp, 6.dp, 20.dp, 22.dp), Arrangement.spacedBy(20.dp)) {
                            listOf(samples?.cpu ?: history.cpu, samples?.memory ?: history.memory).forEachIndexed { i, values ->
                                Column(Modifier.weight(1f).heightIn(min = 114.dp), Arrangement.SpaceBetween) {
                                    Text(s(if (i == 0) R.string.cpu else R.string.memory), style = Body, color = Dim)
                                    Text(values.lastOrNull()?.let { if (i == 0) s(R.string.percent, it.toInt()) else s(R.string.gb, it) }
                                        ?: "–", style = type(28, 700), color = Ink)
                                    Sparkline(values, if (i == 0) Blue else Green)
                                }
                            }
                        }
                    }
                }
                val error = a.connection?.error ?: 0
                if (error != 0) {
                    Spacer(Modifier.height(12.dp))
                    Rows { ListRow(R.drawable.ic_triangle_alert, s(R.string.project_ssh_status), s(error), Tone.Warn,
                        { a.go(Page.Overview) }) }
                }
                Spacer(Modifier.height(12.dp))
                SectionHeader(s(R.string.quick_access), s(R.string.edit)) { a.go(Page.Shortcuts) }
                Shortcuts(a)
            }
            val directory: @Composable () -> Unit = {
                SectionHeader(s(R.string.servers), s(R.string.see_all)) { a.go(Page.Servers) }
                if (!a.preview) HomeProjects(a)
                if (count == 0) {
                    Text(s(R.string.no_hosts), color = Muted, style = Body)
                    Spacer(Modifier.height(12.dp))
                    BottomActions(s(R.string.add_host), { a.go(Page.Add) }, icon = R.drawable.ic_plus)
                }
                if (samples != null && host != null) Rows {
                    samples.servers.forEach { item ->
                        val tone = if (item.running) Tone.Good else Tone.Quiet
                        ListRow(item.icon, item.name, s(R.string.port_detail, item.kind, item.port), tone, { a.review(item.port) }) {
                            StatusChip(s(if (item.running) R.string.running else R.string.stopped), tone)
                        }
                    }
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth >= 780.dp) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Column(Modifier.weight(1f)) { summary() }
                    Column(Modifier.weight(1f)) { directory() }
                } else Column { summary(); Spacer(Modifier.height(12.dp)); directory() }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
fun Shortcuts(a: Actions, local: Boolean = false) {
    val defaults = when {
        local -> listOf(Page.Files, Page.Console, Page.Scripts)
        a.deviceWorkspace -> listOf(Page.Console, Page.Files, Page.Scripts)
        else -> listOf(Page.Console, Page.Files, Page.Desktop)
    }
    val tiles = a.shortcuts.ifEmpty { defaults.map { shortcutByName.getValue(it.name) } }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        tiles.forEach { item ->
            val tint = when (item.page) {
                Page.Files, Page.Docker -> Orange
                Page.Console, Page.Servers, Page.Services -> Blue
                Page.System, Page.Http -> Green
                Page.Logs, Page.Listeners -> Cyan
                else -> Purple
            }
            QuickTile(item.icon, s(item.label), tint, Modifier.weight(1f)) { a.go(item.page) }
        }
    }
}

@Composable
private fun HomeProjects(a: Actions) {
    val status = projectStatus(a)
    Rows {
        a.servers.take(4).forEach { server ->
            ProjectRow(server, status) { a.openServer(server.port.toInt()) }
        }
        if (a.servers.size < 64) ListRow(R.drawable.ic_plus, s(R.string.add_server), s(R.string.project_directory_title),
            onClick = { a.openServer(0) })
    }
    Spacer(Modifier.height(12.dp))
}
