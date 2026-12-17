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
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

data class Server(val name: String, val kind: String, val port: Int, val running: Boolean, val icon: Int, val command: String, val directory: String)
data class Samples(val cpu: List<Float>, val memory: List<Float>, val servers: List<Server>, val sessions: Int, val jobs: Int, val ports: List<Listener>, val devices: List<Pair<String,String>>, val tcpCount: Int, val udpCount: Int, val managedPorts: Set<Int>)

@Composable
fun Home(a: Actions, name: String, count: Int, local: Page, linked: Boolean) {
    val workspaceLabel = s(R.string.workspaces)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxSize().verticalScroll(rememberScrollState())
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
            Card(radius = 24) {
                ListRow(R.drawable.ic_smartphone, name,
                    s(if (a.workspace == "termux") R.string.runtime_sub else R.string.space),
                    onClick = { a.go(local) }, large = true) { Glyph(R.drawable.ic_chevron_right, Dim) }
            }
            Spacer(Modifier.height(16.dp))
            WorkspaceTools(a, remote = false)
            PhoneActions(a, linked)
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
