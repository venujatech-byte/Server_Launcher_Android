package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.ProjectFile
import dev.serverlauncher.data.portMatches
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

data class Listener(val name: String, val address: String, val port: Int, val udp: Boolean, val icon: Int, val tone: Tone) {
    val endpoint: String get() {
        val host = if (':' in address && !address.startsWith("[")) "[$address]" else address
        return readableOutput("$host:$port")
    }
}

@Composable
fun Listeners(a: Actions, name: String, samples: Samples?, startOnManaged: Boolean = false) {
    var query by remember { mutableStateOf("") }
    var filter by remember(startOnManaged) { mutableIntStateOf(if (startOnManaged) 1 else 0) }
    var transport by remember { mutableIntStateOf(0) }
    var request by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<Listener?>(null) }
    val subtitle = if (a.deviceWorkspace) name else s(R.string.workspace_ssh, name)
    selected?.let { item ->
        ListenerDetail(a, subtitle, item) { selected = null }
        return
    }
    val state = if (samples != null && !a.deviceWorkspace) RemoteRead(samples.ports) else remoteRead(a, name, request) { session ->
        session.listeners().map { row ->
            Listener(row.name, row.address, row.port.toInt(), row.udp,
                if (row.udp) R.drawable.ic_network else R.drawable.ic_server, if (row.udp) Tone.Aqua else Tone.Info)
        }
    }
    val rows = state.value
    val managed = samples?.managedPorts ?: a.servers.map { it.port.toInt() }.toSet()
    fun matches(item: Listener) = !item.udp && item.port in managed
    val visible = remember(rows, managed, query, transport, filter) {
        rows.orEmpty().filter { row ->
            (filter == 0 || matches(row) == (filter == 1)) &&
                (transport == 0 || row.udp == (transport == 2)) && portMatches(row.port, query, row.name, row.address)
        }
    }
    ScreenScaffold(s(if (startOnManaged) R.string.ports else R.string.listening), subtitle, a.back, scroll = false, trailing = {
        if (!a.preview && !a.deviceWorkspace) IconButton({ request++ }, enabled = a.verifiedSession != null) {
            Glyph(R.drawable.ic_refresh_cw, description = s(R.string.refresh))
        }
    }) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (rows == null) {
                item { RemoteReadStatus(a, state) }
                return@LazyColumn
            }
            item {
                ProjectSearch(query, s(R.string.search_ports)) { query = it }
                Spacer(Modifier.height(14.dp))
                SegmentedTabs(listOf(s(R.string.all_ports), s(R.string.managed), s(R.string.other)), filter) { filter = it }
                Spacer(Modifier.height(12.dp))
                SegmentedTabs(listOf(s(R.string.listener_protocols), s(R.string.tcp), s(R.string.udp)), transport) { transport = it }
                Spacer(Modifier.height(16.dp))
                val counts = listOf(
                    s(R.string.tcp) to (samples?.tcpCount ?: rows.count { !it.udp }),
                    s(R.string.udp) to (samples?.udpCount ?: rows.count { it.udp }),
                    s(R.string.managed) to rows.count(::matches)
                )
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (maxWidth < 302.dp * LocalDensity.current.fontScale || maxWidth >= 640.dp) {
                        Text(counts.joinToString("  ·  ") { (label, count) -> "$label $count" },
                            Modifier.padding(horizontal = 4.dp), style = Body, color = Muted)
                    } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        counts.forEachIndexed { index, (label, count) ->
                            StatTile(label, count.toString(), Modifier.weight(1f), if (index == 2) Blue else Ink)
                        }
                    }
                }
                SectionHeader(s(R.string.now))
                if (visible.isEmpty()) Text(s(R.string.no_listeners), style = Body, color = Muted)
            }
            items(visible, key = { "${it.udp}:${it.address}:${it.port}" }) { item ->
                Card(radius = 16) {
                    ListRow(item.icon, readableOutput(item.name), item.endpoint, item.tone, { selected = item }) {
                        if (matches(item)) StatusChip(s(R.string.managed), Tone.Good, false)
                        else Text(s(if (item.udp) R.string.udp else R.string.tcp), style = Small, color = item.tone.fg)
                    }
                }
            }
        }
    }
}

@Composable
private fun ListenerDetail(a: Actions, subtitle: String, item: Listener, back: () -> Unit) {
    var adding by remember { mutableStateOf(false) }
    val match = a.servers.firstOrNull { !item.udp && it.port.toInt() == item.port }
    BackHandler { if (adding) adding = false else back() }
    if (adding) {
        val preset = ProjectFile(readableOutput(item.name), item.port, "", "")
        ProjectEditor(a, subtitle, null, { adding = false }, preset) { port ->
            adding = false
            if (port != null) a.openServer(port)
        }
        return
    }
    ScreenScaffold(s(R.string.listener_port, item.port), subtitle, back, actions = {
        if (!a.preview && !item.udp && (match != null || a.servers.size < 64)) {
            BottomActions(s(if (match != null) R.string.listener_project else R.string.listener_import), {
                if (match == null) adding = true else a.openServer(match.port.toInt())
            }, icon = if (match == null) R.drawable.ic_plus else R.drawable.ic_server)
        }
    }) {
        Rows { ListRow(item.icon, readableOutput(item.name), item.endpoint, item.tone, large = true) }
        Spacer(Modifier.height(14.dp))
        KeyValueCard(s(R.string.listener_address) to readableOutput(item.address),
            s(R.string.port) to item.port.toString(),
            s(R.string.listener_transport) to s(if (item.udp) R.string.udp else R.string.tcp))
        Spacer(Modifier.height(14.dp))
        WorkspaceNotice(s(R.string.listener_snapshot), s(R.string.listener_notice))
        if (item.udp) Text(s(R.string.listener_udp_notice), style = Body, color = Muted)
    }
}
