package dev.serverlauncher.ui.nav

import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*

@Composable
fun Workspaces(hosts: List<Host>, active: String?, linked: Boolean, devices: List<Pair<String,String>>, openDevice: () -> Unit, close: () -> Unit,
               add: () -> Unit, choose: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val filtered by remember(hosts) { derivedStateOf {
        hosts.filter { it.name.contains(query,true) || it.os.contains(query,true) }
    } }
    ScreenScaffold(s(R.string.workspaces), s(R.string.choose), close, trailing = {
        IconButton(add) { Glyph(R.drawable.ic_plus, description = s(R.string.add_host)) }
    }) {
        SearchField(query, s(R.string.search_workspaces), { query = it }) {
            IconButton(add) { Glyph(R.drawable.ic_plus, description = s(R.string.add_host)) }
        }
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.device))
        Rows {
            if (s(R.string.phone).contains(query,true))
                ListRow(R.drawable.ic_smartphone, s(R.string.phone), s(R.string.space), onClick = { choose("phone") })
            if (s(R.string.termux).contains(query,true))
                ListRow(R.drawable.ic_terminal, s(R.string.termux), s(if (linked) R.string.linked_detail else R.string.optional),
                    Tone.Violet, { choose("termux") })
        }
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.hosts), s(R.string.add_host), add)
        if (filtered.isNotEmpty()) Rows {
            filtered.forEach { host -> key(host.id) {
                val tone = if (host.online) Tone.Good else Tone.Quiet
                ListRow(if (host.online) R.drawable.ic_server else R.drawable.ic_monitor, host.name,
                    if (host.config != null) host.os else host.os + "  ·  " + host.detail, tone, { choose(host.id) }) {
                    if (host.id == active) Glyph(R.drawable.ic_check, Green)
                    else HostStatus(host)
                }
            } }
        }
        val matches = devices.filter { it.first.contains(query,true) }
        if (matches.isNotEmpty()) {
            Spacer(Modifier.height(18.dp))
            SectionHeader(s(R.string.connected_devices))
            Rows {
                for ((name,detail) in matches)
                    ListRow(R.drawable.ic_smartphone, name, detail, onClick = openDevice)
            }
        }
    }
}

@Composable
fun HostStatus(host: Host) {
    val label = when {
        host.online -> R.string.online
        host.config != null -> R.string.not_checked
        else -> R.string.offline
    }
    StatusChip(s(label), if (host.online) Tone.Good else Tone.Quiet)
}
