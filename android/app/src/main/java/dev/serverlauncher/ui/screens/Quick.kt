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

private data class Action(val id: String, val title: String, val detail: String, val icon: Int,
                          val tone: Tone, val route: Page = Page.Placeholder, val external: Boolean = false, val port: Int? = null)

@Composable
fun Quick(a: Actions, name: String, samples: Samples?) {
    val registry = buildList {
        add(Action("terminal", s(R.string.open_terminal), s(R.string.ssh_detail, name), R.drawable.ic_terminal, Tone.Info, Page.Console))
        samples?.servers?.takeIf { it.isNotEmpty() }?.let { servers ->
            add(Action("logs", s(R.string.view_logs), servers.getOrElse(1) { servers.first() }.name, R.drawable.ic_file_text, Tone.Violet))
            add(Action("start", s(R.string.start_server, servers.last().name.lowercase()), s(R.string.group_name, servers.first().name), R.drawable.ic_play, Tone.Good))
            add(Action("group", s(R.string.start_group), s(R.string.group_count, servers.first().name, servers.size), R.drawable.ic_boxes, Tone.Info))
            add(Action("docs", s(R.string.docs), s(R.string.private_preview), R.drawable.ic_external_link, Tone.Good, external = true))
        }
        if (!a.preview) {
            add(Action("logs", s(R.string.view_logs), name, R.drawable.ic_list_tree, Tone.Violet, Page.Logs))
            if (a.connection == null) a.servers.forEach { server ->
                val port = server.port.toInt()
                add(Action(a.project(port),s(R.string.start_server,server.name),
                    s(R.string.port_detail,server.command,port),R.drawable.ic_play,Tone.Good,Page.Review,port = port))
            }
            add(Action("switch",s(R.string.switch_workspace),s(R.string.choose),R.drawable.ic_server,Tone.Info))
            add(Action("add",s(R.string.add_host),s(R.string.hosts),R.drawable.ic_plus,Tone.Good,Page.Add))
            add(Action("runtime",s(R.string.runtime_title),s(R.string.android_crumb),R.drawable.ic_smartphone,Tone.Violet,Page.Android))
            if (a.connection != null) {
                add(Action("listeners",s(R.string.listeners),s(R.string.workspace_ssh,name),R.drawable.ic_network,Tone.Aqua,Page.Listeners))
                add(Action("edit",s(R.string.edit_remote),name,R.drawable.ic_settings,Tone.Info,Page.General))
            }
        }
        add(Action("theme", s(R.string.change_theme), s(R.string.appearance), R.drawable.ic_palette, Tone.Violet, Page.Appearance))
        add(Action("desktop", s(R.string.connect_desktop), s(R.string.rdp_detail, name), R.drawable.ic_monitor, Tone.Info, Page.Desktop))
    }
    var query by remember { mutableStateOf("") }
    val recent = if (a.preview) listOf("terminal","logs","start") else a.recent
    ScreenScaffold(s(R.string.quick_launch), s(R.string.quick_sub), a.back, trailing = { Glyph(R.drawable.ic_search) }) {
        SearchField(query, s(R.string.find_action), { query = it }) {
            IconButton({ query = "" }) { Glyph(R.drawable.ic_x, description = s(R.string.clear_search)) }
        }
        val filtered by remember(registry) { derivedStateOf {
            registry.filter { it.title.contains(query,true) || it.detail.contains(query,true) }
        } }
        val groups = listOf(recent.mapNotNull { id -> filtered.find { it.id == id } }, filtered.filter { it.id !in recent })
        groups.forEachIndexed { i, group ->
            if (group.isNotEmpty()) {
                Spacer(Modifier.height(18.dp))
                SectionHeader(s(if (i == 0) R.string.recent else R.string.suggested))
                Rows {
                    group.forEach { item ->
                        ListRow(item.icon, item.title, item.detail, item.tone, {
                            if (!a.preview) a.record(item.id)
                            when {
                                item.port != null -> a.review(item.port)
                                item.id == "switch" -> a.panel()
                                else -> a.go(item.route)
                            }
                        }) {
                            if (i == 0 || item.external) Glyph(R.drawable.ic_arrow_up_right, item.tone.fg, 18)
                            else Glyph(R.drawable.ic_chevron_right, Dim, 16)
                        }
                    }
                }
            }
        }
    }
}
