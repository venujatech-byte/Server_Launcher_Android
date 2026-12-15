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
        SectionHeader(s(R.string.quick_access), s(R.string.edit)) { a.go(Page.Placeholder) }
        Shortcuts(a)
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.servers), s(R.string.see_all)) { a.go(Page.Servers) }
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
