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
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

data class Listener(val name: String, val address: String, val port: Int, val udp: Boolean, val icon: Int, val tone: Tone)

@Composable
fun Listeners(a: Actions, name: String, samples: Samples?) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableIntStateOf(0) }
    val items = samples?.ports.orEmpty()
    val managed = remember(samples) { samples?.servers.orEmpty().map { it.port }.toSet() }
    val visible by remember(items,managed) { derivedStateOf {
        items.filter { (filter == 0 || (it.port in managed) == (filter == 1)) &&
            (it.name.contains(query,true) || it.port.toString().contains(query)) }
    } }
    val pending = { a.go(Page.Placeholder) }
    ScreenScaffold(s(R.string.listening),s(R.string.workspace_ssh,name),a.back,
        trailing = { IconButton(pending) { Glyph(R.drawable.ic_refresh_cw,description = s(R.string.refresh)) } }) {
        SearchField(query,s(R.string.search_ports),{ query = it }) {
            IconButton(pending) { Glyph(R.drawable.ic_sliders_horizontal,description = s(R.string.more)) }
        }
        Spacer(Modifier.height(18.dp))
        SegmentedTabs(listOf(s(R.string.all_ports),s(R.string.managed),s(R.string.other)),filter) { filter = it }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(s(R.string.tcp),items.count { !it.udp }.toString(),Modifier.weight(1f))
            StatTile(s(R.string.udp),items.count { it.udp }.toString(),Modifier.weight(1f))
            StatTile(s(R.string.managed),items.count { it.port in managed }.toString(),Modifier.weight(1f),Blue)
        }
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.now),s(R.string.refresh),pending)
        if (visible.isNotEmpty()) Rows {
            visible.forEach { item -> key(item.address,item.port,item.udp) {
                ListRow(item.icon,item.name,item.address + ":" + item.port,item.tone,pending) {
                    if (item.port in managed) StatusChip(s(R.string.managed),Tone.Good,false)
                    else Text(s(if (item.udp) R.string.udp else R.string.tcp),style = Small,color = item.tone.fg)
                }
            } }
        }
    }
}
