package dev.serverlauncher.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.screens.formatRemoteUptime
import dev.serverlauncher.ui.screens.verifiedSession
import dev.serverlauncher.ui.theme.*

/** Reachability describes the selected endpoint, never SSH login, identity, or trust. */
enum class WorkspaceReachability { Unknown, Checking, Reachable, Unreachable }

@Composable
fun Workspaces(open: Boolean, hosts: List<Host>, active: String?, linked: Boolean, devices: List<Pair<String,String>>, openDevice: () -> Unit, close: () -> Unit,
               add: () -> Unit, reachability: (Host) -> WorkspaceReachability = { WorkspaceReachability.Unknown },
               choose: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val filtered by remember(hosts) { derivedStateOf {
        hosts.filter { it.name.contains(query,true) || it.os.contains(query,true) }
    } }
    ScreenScaffold(s(R.string.workspaces),s(R.string.choose),close,scroll = false) {
        LazyColumn {
            item("local") {
                SearchField(query, s(R.string.search_workspaces), { query = it })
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
            }
            itemsIndexed(filtered, key = { _, host -> host.id }) { index, host ->
                val status = if (open && !host.online) reachability(host) else WorkspaceReachability.Unknown
                val top = if (index == 0) 24.dp else 0.dp
                val bottom = if (index == filtered.lastIndex) 24.dp else 0.dp
                Box(Modifier.clip(RoundedCornerShape(top,top,bottom,bottom)).background(SurfaceColor)
                    .padding(top = top / 6,bottom = bottom / 6)) {
                    WorkspaceHostRow(host,host.id == active,status) { choose(host.id) }
                }
            }
            item("devices") {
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
    }
}

@Composable
private fun WorkspaceHostRow(host: Host, active: Boolean, status: WorkspaceReachability, choose: () -> Unit) {
    val address = host.config?.address ?: host.info?.address
    val detail = remember(address,host.os,host.detail) {
        listOf(host.os,host.detail).filter { it.isNotBlank() && it != "–" && it != address }.joinToString(" · ")
    }
    val tone = when {
        host.online || status == WorkspaceReachability.Reachable -> Tone.Good
        status == WorkspaceReachability.Unreachable -> Tone.Danger
        else -> Tone.Quiet
    }
    val spoken = s(if (host.online) R.string.workspace_ssh_connected else when (status) {
        WorkspaceReachability.Unknown -> R.string.not_checked
        WorkspaceReachability.Checking -> R.string.workspace_ssh_checking
        WorkspaceReachability.Reachable -> R.string.workspace_ssh_reachable
        WorkspaceReachability.Unreachable -> R.string.workspace_ssh_unreachable
    })
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).tap(choose)
        .semantics { selected = active; stateDescription = spoken }.padding(horizontal = 12.dp,vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),verticalAlignment = Alignment.CenterVertically) {
        Badge(if (host.online) R.drawable.ic_server else R.drawable.ic_monitor,tone)
        Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(readableOutput(host.name),style = Label,color = Ink,maxLines = 2,overflow = TextOverflow.Ellipsis)
            if (!address.isNullOrBlank()) Text(readableOutput(address),style = Body,color = Dim,
                maxLines = 1,softWrap = false,overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) Text(readableOutput(detail),style = Body,color = Dim,
                maxLines = 2,overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.size(24.dp)) {
            if (active) Box(Modifier.align(Alignment.CenterStart)) { Glyph(R.drawable.ic_check,Blue,15) }
            Box(Modifier.align(Alignment.CenterEnd).size(7.dp).background(tone.fg,CircleShape))
        }
    }
}

/** A live SFTP-only session can be authenticated without supporting shell metrics. */
@Composable
internal fun Actions.displayHost(saved: Host?): Host? {
    if (saved == null || connection?.host != saved || verifiedSession == null) return saved
    val stats = connection.stats
    val uptime = stats?.seconds?.toLong()?.takeIf { it >= 0 }?.let { formatRemoteUptime(it) }
    return saved.copy(online = true, os = stats?.os ?: saved.os,
        detail = stats?.let { s(R.string.latency_ms,it.latencyMs.toLong()) } ?: "–",
        info = saved.info?.copy(uptime = uptime ?: "–", services = stats?.services?.toString() ?: "–",
            verified = true))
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
