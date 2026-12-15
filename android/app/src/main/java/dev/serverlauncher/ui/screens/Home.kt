package dev.serverlauncher.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import uniffi.server_launcher_core.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.serverlauncher.data.rememberMetrics
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

data class Server(val name: String, val kind: String, val port: Int, val running: Boolean, val icon: Int, val command: String, val directory: String)
data class Samples(val cpu: List<Float>, val memory: List<Float>, val servers: List<Server>, val sessions: Int, val jobs: Int, val ports: List<Listener>, val devices: List<Pair<String,String>>, val tcpCount: Int, val udpCount: Int, val managedPorts: Set<Int>)

@Composable
fun Home(a: Actions, host: Host?, name: String, count: Int, samples: Samples?, local: Page) {
    val history = rememberMetrics(a.connection, a.covered)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Row(Modifier.heightIn(min = 76.dp).padding(bottom = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(a.panel, Modifier.offset(x = (-4).dp)) { Badge(R.drawable.ic_server, Tone.Info, 40) }
            Column(Modifier.weight(1f), Arrangement.spacedBy(7.dp)) {
                Text(s(R.string.app_name), style = Title, color = Ink)
                Text(if (count == 1) s(R.string.one_host) else s(R.string.saved_hosts, count), style = Body, color = Muted)
            }
            IconButton({ a.go(Page.Quick) }, Modifier.offset(x = 4.dp)) { Glyph(R.drawable.ic_search, size = 24, description = s(R.string.quick_launch)) }
        }
        Card(radius = 24) {
            ListRow(R.drawable.ic_server, name, host?.let { s(R.string.ssh_detail,it.os) } ?: s(R.string.space),
                onClick = { a.go(if (host == null) local else Page.Overview) }, large = true) {
                if (host != null) HostStatus(host)
            }
            if (host != null) Row(Modifier.padding(20.dp,6.dp,20.dp,22.dp), Arrangement.spacedBy(20.dp)) {
                listOf(samples?.cpu ?: history.cpu, samples?.memory ?: history.memory).forEachIndexed { i, values ->
                    Column(Modifier.weight(1f).height(114.dp), Arrangement.SpaceBetween) {
                        Text(s(if (i == 0) R.string.cpu else R.string.memory), style = Body, color = Dim)
                        Text(values.lastOrNull()?.let { if (i == 0) s(R.string.percent, it.toInt()) else s(R.string.gb, it) }
                            ?: "–", style = type(28,700), color = Ink)
                        Sparkline(values, if (i == 0) Blue else Green)
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        if (a.connection != null && a.connection.error != 0) {
            Text(s(a.connection.error),style = Body,color = Red,modifier = Modifier.clickable { a.go(Page.Overview) })
            Spacer(Modifier.height(12.dp))
        }
        SectionHeader(s(R.string.quick_access), s(R.string.edit)) { a.go(Page.Placeholder) }
        Shortcuts(a)
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.servers), s(R.string.see_all)) { a.go(Page.Servers) }
        if (!a.preview) SavedServers(a)
        if (count == 0) {
            Text(s(R.string.no_hosts), color = Muted, style = Body)
            Spacer(Modifier.height(12.dp))
            BottomActions(s(R.string.add_host), { a.go(Page.Add) }, icon = R.drawable.ic_plus)
        }
        if (samples != null && host != null) Rows {
            samples.servers.forEachIndexed { i, item ->
                val tone = if (item.running) Tone.Good else Tone.Quiet
                ListRow(item.icon, item.name, s(R.string.port_detail, item.kind, item.port), tone, { a.review(i) }) {
                    StatusChip(s(if (item.running) R.string.running else R.string.stopped), tone)
                }
            }
        }
    }
}

@Composable
fun Shortcuts(a: Actions, local: Boolean = false) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val items = if (local) listOf(R.drawable.ic_folder, R.drawable.ic_terminal, R.drawable.ic_scroll_text)
            else listOf(R.drawable.ic_terminal, R.drawable.ic_folder, R.drawable.ic_monitor)
        val labels = if (local) listOf(R.string.files, R.string.terminal, R.string.scripts)
            else listOf(R.string.terminal, R.string.files, R.string.desktop)
        items.forEachIndexed { i, icon ->
            QuickTile(icon, s(labels[i]), when (icon) {
                R.drawable.ic_folder -> Orange
                R.drawable.ic_terminal -> Blue
                else -> Purple
            }, Modifier.weight(1f)) { a.go(Page.Placeholder) }
        }
    }
}

@Composable
fun runningPorts(a: Actions): Set<Int>? {
    val session = a.connection?.session
    return produceState<Set<Int>?>(null, a.servers, session, a.covered) {
        value = null
        if (a.servers.isEmpty()) value = emptySet()
        else if (!a.covered) {
            if (a.connection == null) value = withContext(Dispatchers.IO) {
                a.servers.filter { localRunning(it.port) }.map { it.port.toInt() }.toSet()
            } else if (session != null) try {
                value = session.listeners().filterNot { it.udp }.map { it.port.toInt() }.toSet()
            } catch (_: RemoteException) { value = null }
        }
    }.value
}

@Composable
private fun SavedServers(a: Actions) {
    val running = runningPorts(a)
    var edit by remember { mutableIntStateOf(-1) }
    Rows {
        a.servers.forEachIndexed { index, server ->
            val port = server.port.toInt()
            val online = running?.contains(port)
            val tone = if (online == true) Tone.Good else Tone.Quiet
            ListRow(R.drawable.ic_box,server.name,s(R.string.port_detail,"Node.js",port),tone,
                { if (a.connection == null) a.review(index) else edit = index }) {
                StatusChip(s(when (online) { true -> R.string.running; false -> R.string.stopped; null -> R.string.not_checked }),tone)
                IconButton({ edit = index }) { Glyph(R.drawable.ic_settings,description = s(R.string.edit_server)) }
            }
        }
        ListRow(R.drawable.ic_plus,s(R.string.add_server),s(R.string.servers),onClick = { edit = a.servers.size })
    }
    Spacer(Modifier.height(12.dp))
    if (edit >= 0) key(edit) {
        val old = a.servers.getOrNull(edit)
        var name by remember { mutableStateOf(old?.name.orEmpty()) }
        var cwd by remember { mutableStateOf(old?.cwd.orEmpty()) }
        var port by remember { mutableStateOf(old?.port?.toString().orEmpty()) }
        var command by remember { mutableStateOf(old?.command ?: "npm run dev") }
        var invalid by remember { mutableStateOf(false) }
        var remove by remember { mutableStateOf(false) }
        val close = { edit = -1 }
        AlertDialog(onDismissRequest = close, containerColor = SurfaceColor,
            title = { Text(s(if (remove) R.string.delete_server else if (old == null) R.string.add_server else R.string.edit_server),color = Ink) },
            text = { if (remove) Text(old?.name.orEmpty(),color = Ink) else Column(Modifier.verticalScroll(rememberScrollState())) {
                FieldRow(s(R.string.display_name),name,onValue = { name = it })
                FieldRow(s(R.string.port),port,onValue = { port = it })
                FieldRow(s(R.string.relative_directory),cwd,onValue = { cwd = it })
                FieldRow(s(R.string.command),command,onClick = { command = if (command == "npm start") "npm run dev" else "npm start" }) { Glyph(R.drawable.ic_chevron_down,Blue) }
                if (invalid) Text(s(R.string.server_error),color = Red)
                if (old != null) TextButton({ remove = true }) { Text(s(R.string.delete_server),color = Red) }
            } },
            dismissButton = { TextButton(close) { Text(s(R.string.cancel_run)) } },
            confirmButton = { TextButton({
                val number = port.toUShortOrNull()
                if (remove && old != null) a.saveServer(old.port,null,close)
                else if (number == null || number.toInt() == 0 || name.isBlank() || cwd.isBlank() ||
                    a.servers.any { it != old && it.port == number } || cwd.split('/').any { it.isEmpty() || it == "." || it == ".." ||
                        it.startsWith("-") || it.any { c -> !c.isLetterOrDigit() && c !in "._-" } }) invalid = true
                else a.saveServer(old?.port ?: 0u,SavedServer(name.trim(),number,cwd,command),close)
            }) { Text(s(if (remove) R.string.delete_server else R.string.save_server),color = if (remove) Red else Blue) } })
    }
}
