package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

private data class Action(val id: String, val title: String, val detail: String, val icon: Int,
                          val tone: Tone, val route: Page = Page.Placeholder, val external: Boolean = false, val port: Int? = null)

@Composable
fun Quick(a: Actions, name: String, samples: Samples?) {
    key(a.workspace, a.preview) { WorkspaceQuick(a, name, samples) }
}

@Composable
private fun registry(a: Actions, name: String, samples: Samples?): List<Action> =
    buildList {
        add(Action("terminal", s(R.string.open_terminal), if (a.deviceWorkspace) name else s(R.string.ssh_detail, name), R.drawable.ic_terminal, Tone.Info, Page.Console))
        samples?.servers?.takeIf { a.preview && it.isNotEmpty() }?.let { servers ->
            add(Action("logs", s(R.string.view_logs), servers.getOrElse(1) { servers.first() }.name, R.drawable.ic_file_text, Tone.Violet))
            add(Action("start", s(R.string.start_server, servers.last().name.lowercase()), s(R.string.group_name, servers.first().name), R.drawable.ic_play, Tone.Good))
            add(Action("group", s(R.string.start_group), s(R.string.group_count, servers.first().name, servers.size), R.drawable.ic_boxes, Tone.Info))
            add(Action("docs", s(R.string.docs), s(R.string.private_preview), R.drawable.ic_external_link, Tone.Good, external = true))
        }
        if (!a.preview) {
            add(Action("logs", s(R.string.view_logs), name, R.drawable.ic_list_tree, Tone.Violet, Page.Logs))
            a.servers.forEach { server ->
                val port = server.port.toInt()
                val hint = if (a.deviceWorkspace) R.string.quick_project_review else R.string.quick_project_open
                add(Action(a.project(port), server.name, s(hint, port), R.drawable.ic_box, Tone.Good, port = port))
            }
            add(Action("switch",s(R.string.switch_workspace),s(R.string.choose),R.drawable.ic_server,Tone.Info))
            add(Action("add",s(R.string.add_host),s(R.string.hosts),R.drawable.ic_plus,Tone.Good,Page.Add))
            add(Action("runtime",s(R.string.runtime_title),s(R.string.android_crumb),R.drawable.ic_smartphone,Tone.Violet,Page.Android))
            if (!a.deviceWorkspace) {
                add(Action("listeners",s(R.string.listeners),s(R.string.workspace_ssh,name),R.drawable.ic_network,Tone.Aqua,Page.Listeners))
                add(Action("edit",s(R.string.edit_remote),name,R.drawable.ic_settings,Tone.Info,Page.General))
            }
        }
        add(Action("theme", s(R.string.change_theme), s(R.string.appearance), R.drawable.ic_palette, Tone.Violet, Page.Appearance))
        add(Action("desktop", s(R.string.connect_desktop), s(R.string.rdp_detail, name), R.drawable.ic_monitor, Tone.Info, Page.Desktop))
    }

@Composable
private fun WorkspaceQuick(a: Actions, name: String, samples: Samples?) {
    var query by remember { mutableStateOf("") }
    var review by remember { mutableStateOf<WorkRequest?>(null) }
    var output by remember { mutableStateOf<ExecutionOutput?>(null) }
    var reviewedTarget by remember { mutableStateOf("") }
    output?.let { result ->
        ExecutionResult(reviewedTarget, result) { output = null }
        return
    }
    review?.let { pending ->
        WorkReview(a, reviewedTarget, pending) { result -> output = result; review = null }
        return
    }
    val term = query.trim()
    val search = !a.preview && !a.covered && term.isNotEmpty()
    var refresh by remember { mutableIntStateOf(0) }
    val commands = if (search) readSnippets(a, "commands", refresh) else null
    val scripts = if (search) readSnippets(a, "scripts", refresh) else null
    val loading = search && (commands == null || scripts == null)
    val failed = commands?.isFailure == true || scripts?.isFailure == true
    val commandHits = remember(commands, term) { quickHits(commands?.getOrNull(), term) }
    val scriptHits = remember(scripts, term) { quickHits(scripts?.getOrNull(), term) }
    val recent = if (a.preview) listOf("terminal", "logs", "start") else a.recent
    val filtered = registry(a, name, samples).filter { it.title.contains(term, true) || it.detail.contains(term, true) }
    val groups = listOf(recent.mapNotNull { id -> filtered.find { it.id == id } }, filtered.filter { it.id !in recent })
    val local = a.deviceWorkspace
    val runtime = a.integration
    val profile = if (local) runtime?.selectedProfile else null
    val target = when {
        !local -> s(R.string.workspace_ssh, name)
        profile != null -> s(R.string.console_profile, profile)
        else -> s(R.string.termux)
    }
    val available = when {
        commandHits.isEmpty() && scriptHits.isEmpty() -> false
        !local -> a.verifiedSession != null
        else -> runtime?.linked == true && (profile == null || profile in runtime.profiles)
    }
    val hint = when {
        available -> s(R.string.quick_review_target, target)
        local -> s(R.string.console_link_hint)
        else -> s(R.string.connect_first)
    }
    fun choose(hit: QuickHit, script: Boolean) {
        if (!search || review != null) return
        if (!available) {
            a.go(if (!local) Page.Overview else if (profile == null) Page.Setup else Page.Proot)
            return
        }
        val book = if (script) scripts else commands
        val item = book?.getOrNull()?.entries?.singleOrNull { it.id == hit.id } ?: return
        reviewedTarget = target
        review = snippetRequest(a, item, if (script) ActivityKind.Script else ActivityKind.Command, profile)
    }
    ScreenScaffold(s(R.string.quick_launch), s(R.string.quick_sub), a.back, scroll = false) {
        ProjectSearch(query, s(R.string.find_action)) { if (it.length <= 120) query = it }
        val list = rememberLazyListState()
        LaunchedEffect(term) { list.scrollToItem(0) }
        LazyColumn(Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            quickSection(commandHits, false, hint, ::choose)
            quickSection(scriptHits, true, hint, ::choose)
            if (loading) item { Text(s(R.string.console_loading), style = Body, color = Muted) }
            if (failed) item {
                ListRow(R.drawable.ic_refresh_cw, s(R.string.retry), s(R.string.console_load_error),
                    Tone.Warn, { refresh++ })
            }
            if (!loading && !failed && commandHits.isEmpty() && scriptHits.isEmpty() && filtered.isEmpty())
                item { Text(s(R.string.quick_empty), style = Body, color = Muted) }
            groups.forEachIndexed { i, group ->
                if (group.isNotEmpty()) {
                    item { SectionHeader(s(if (i == 0) R.string.recent else R.string.suggested)) }
                    items(group) { action ->
                        Card(radius = 16) {
                            ListRow(action.icon, action.title, action.detail, action.tone, {
                                if (!a.preview && (action.port == null || local)) a.record(action.id)
                                when {
                                    action.port != null && local -> a.review(action.port)
                                    action.port != null -> a.openServer(action.port)
                                    action.id == "switch" -> a.panel()
                                    else -> a.go(action.route)
                                }
                            }) {
                                if (i == 0 || action.external) Glyph(R.drawable.ic_arrow_up_right, action.tone.fg, 18)
                                else Glyph(R.drawable.ic_chevron_right, Dim, 16)
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun LazyListScope.quickSection(hits: List<QuickHit>, script: Boolean, hint: String,
                                        choose: (QuickHit, Boolean) -> Unit) {
    if (hits.isEmpty()) return
    item { SectionHeader(s(if (script) R.string.scripts else R.string.console_commands)) }
    items(hits, key = { "$script:${it.id}" }) { hit ->
        Card(radius = 16) {
            ListRow(if (script) R.drawable.ic_scroll_text else R.drawable.ic_terminal,
                hit.name, if (hit.group.isBlank()) hint else "${hit.group} · $hint",
                if (script) Tone.Violet else Tone.Info, { choose(hit, script) })
        }
    }
}
