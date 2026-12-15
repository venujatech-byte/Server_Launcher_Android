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

@Composable
fun More(a: Actions, name: String, linked: Boolean, remote: Boolean) {
    val icons = listOf(R.drawable.ic_chart_line, R.drawable.ic_settings, R.drawable.ic_box,
        R.drawable.ic_folder, R.drawable.ic_monitor, R.drawable.ic_network, R.drawable.ic_smartphone,
        R.drawable.ic_globe, R.drawable.ic_scroll_text)
    val colors = listOf(Green,Blue,Orange,Orange,Purple,Cyan,Blue,Green,Purple)
    val labels = listOf(R.string.sensors,R.string.services,R.string.apps,R.string.files,
        R.string.desktop,R.string.ports,R.string.devices,R.string.http,R.string.scripts)
    val pages = listOf(Page.System, Page.Services, Page.Apps, Page.Files, Page.Desktop,
        Page.Listeners, Page.Devices, Page.Http, Page.Scripts)
    val settings = { a.go(Page.Settings) }
    ScreenScaffold(s(R.string.more), if (remote) s(R.string.workspace_ssh,name) else name, a.panel, trailing = {
        IconButton(settings) { Glyph(R.drawable.ic_settings, description = s(R.string.settings)) }
    }, leading = R.drawable.ic_layout_grid) {
        SectionHeader(s(R.string.workspace_tools), s(R.string.change_host), a.panel)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            labels.indices.chunked(3).forEach { group ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    group.forEach { i ->
                        QuickTile(icons[i], s(labels[i]), colors[i], Modifier.weight(1f)) {
                            a.go(pages[i])
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.on_phone))
        Rows {
            ListRow(R.drawable.ic_terminal, s(R.string.runtime_title), s(R.string.runtime_sub),
                onClick = { a.go(if (linked) Page.Termux else Page.Setup) })
            ListRow(R.drawable.ic_list_tree, s(R.string.logs), s(R.string.log_detail), Tone.Aqua, { a.go(Page.Logs) })
            ListRow(R.drawable.ic_settings, s(R.string.settings), s(R.string.settings_sub), onClick = settings)
        }
    }
}
