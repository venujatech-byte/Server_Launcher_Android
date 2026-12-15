package dev.serverlauncher.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.*
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.messageId
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import uniffi.server_launcher_core.RemoteException
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

data class Listener(val name: String, val address: String, val port: Int, val udp: Boolean, val icon: Int, val tone: Tone)

@Composable
fun Listeners(a: Actions, name: String, samples: Samples?) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableIntStateOf(0) }
    val connection = a.connection
    var request by remember { mutableIntStateOf(0) }
    var result by remember(connection) { mutableStateOf<List<Listener>?>(null) }
    var error by remember(connection) { mutableIntStateOf(0) }
    var loading by remember(connection) { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(connection,request,lifecycle) {
        if (connection == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            loading = true
            error = 0
            try {
                connection.load()
                val session = connection.session
                if (session == null) error = connection.error.takeIf { it != 0 } ?: R.string.trust_needed
                else result = session.listeners().map { row ->
                    Listener(row.name,row.address,row.port.toInt(),row.udp,
                        if (row.udp) R.drawable.ic_network else R.drawable.ic_server,
                        if (row.udp) Tone.Aqua else Tone.Info)
                }
            } catch (e: RemoteException) {
                error = e.messageId()
                result = null
            } finally { loading = false }
        }
    }
    val rows = samples?.ports ?: result
    val sockets = rows.orEmpty()
    val managed = samples?.managedPorts ?: a.servers.map { it.port.toInt() }.toSet()
    val visible by remember(sockets,managed) { derivedStateOf {
        sockets.filter { (filter == 0 || (it.port in managed) == (filter == 1)) &&
            (it.name.contains(query,true) || it.port.toString().contains(query)) }
    } }
    val pending = { a.go(Page.Placeholder) }
    val refresh: () -> Unit = { if (connection == null) pending() else if (!loading) request++ }
    ScreenScaffold(s(R.string.listening),if (connection == null && !a.preview) name else s(R.string.workspace_ssh,name),a.back,scroll = false,
        trailing = { IconButton(refresh) { Glyph(R.drawable.ic_refresh_cw,description = s(R.string.refresh)) } }) {
        SearchField(query,s(R.string.search_ports),{ query = it }) {
            IconButton(pending) { Glyph(R.drawable.ic_sliders_horizontal,description = s(R.string.more)) }
        }
        Spacer(Modifier.height(18.dp))
        SegmentedTabs(listOf(s(R.string.all_ports),s(R.string.managed),s(R.string.other)),filter) { filter = it }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(s(R.string.tcp),(samples?.tcpCount ?: rows?.count { !it.udp })?.toString() ?: "–",Modifier.weight(1f))
            StatTile(s(R.string.udp),(samples?.udpCount ?: rows?.count { it.udp })?.toString() ?: "–",Modifier.weight(1f))
            StatTile(s(R.string.managed),rows?.count { it.port in managed }?.toString() ?: "–",Modifier.weight(1f),Blue)
        }
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.now),s(R.string.refresh),refresh)
        when {
            !a.preview && connection == null -> Text(s(R.string.select_linux),Modifier.clickable { a.panel() },style = Label,color = Blue)
            loading -> Text(s(R.string.connecting),style = Body,color = Muted)
            error != 0 -> Text(s(error),style = Body,color = Red)
            visible.isEmpty() -> Text(s(R.string.no_listeners),style = Body,color = Muted)
        }
        if (visible.isNotEmpty()) LazyColumn(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(SurfaceColor),
            contentPadding = PaddingValues(vertical = 4.dp)) {
            items(visible, key = { "${it.udp}:${it.address}:${it.port}" }) { item ->
                ListRow(item.icon,item.name,item.address + ":" + item.port,item.tone,pending) {
                    if (item.port in managed) StatusChip(s(R.string.managed),Tone.Good,false)
                    else Text(s(if (item.udp) R.string.udp else R.string.tcp),style = Small,color = item.tone.fg)
                }
            }
        }
    }
}
