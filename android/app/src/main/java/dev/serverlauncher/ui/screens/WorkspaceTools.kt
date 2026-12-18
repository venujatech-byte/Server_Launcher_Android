package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*

private data class HomeTool(val route: Page, val label: Int, val icon: Int, val tone: Tone)

private val files = HomeTool(Page.Files, R.string.files, R.drawable.ic_folder, Tone.Violet)
private val services = HomeTool(Page.Services, R.string.service_title, R.drawable.ic_settings, Tone.Info)
private val ports = HomeTool(Page.Ports, R.string.ports, R.drawable.ic_network, Tone.Good)
private val http = HomeTool(Page.Http, R.string.http, R.drawable.ic_globe, Tone.Aqua)
private val phoneTools = listOf(services, files, ports,
    HomeTool(Page.Devices, R.string.devices, R.drawable.ic_smartphone, Tone.Info), http)
private val remoteTools = listOf(files,
    HomeTool(Page.Desktop, R.string.desktop, R.drawable.ic_monitor, Tone.Violet),
    HomeTool(Page.Listeners, R.string.listeners, R.drawable.ic_activity, Tone.Aqua),
    http, services, ports)

@Composable
internal fun WorkspaceTools(a: Actions, remote: Boolean) {
    SectionHeader(s(R.string.workspace_tools))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth < 300.dp * LocalDensity.current.fontScale) 2 else 3
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            (if (remote) remoteTools else phoneTools).chunked(columns).forEach { group ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    group.forEach { item ->
                        QuickTile(item.icon, s(item.label), item.tone.fg, Modifier.weight(1f)) { a.go(item.route) }
                    }
                    repeat(columns - group.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
internal fun PhoneActions(a: Actions, linked: Boolean) {
    Spacer(Modifier.height(18.dp))
    SectionHeader(s(R.string.on_phone))
    Rows {
        ListRow(R.drawable.ic_terminal, s(R.string.runtime_title), s(R.string.runtime_sub),
            onClick = { a.go(if (linked) Page.Termux else Page.Setup) })
        ListRow(R.drawable.ic_list_tree, s(R.string.logs), s(R.string.log_detail), Tone.Aqua, { a.go(Page.Logs) })
        ListRow(R.drawable.ic_settings, s(R.string.settings), s(R.string.settings_sub), onClick = { a.go(Page.Settings) })
    }
}

@Composable
internal fun PhonePorts(a: Actions, name: String) {
    ScreenScaffold(s(R.string.ports), name, a.back) {
        WorkspaceNotice(s(R.string.home_configured_ports), s(R.string.home_configured_ports_detail))
        Spacer(Modifier.height(12.dp))
        if (a.servers.isEmpty()) Text(s(R.string.home_no_configured_ports), style = Body, color = Muted)
        else Rows {
            a.servers.sortedBy { it.port }.forEach { item ->
                val port = item.port.toInt()
                ListRow(R.drawable.ic_network, readableOutput(item.name), s(R.string.listener_port, port),
                    onClick = { a.openServer(port) })
            }
        }
    }
}
