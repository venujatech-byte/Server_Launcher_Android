package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.server_launcher_core.readNotebook

/** Called only after the user selects a specific entry or types a one-shot request. */
internal fun snippetRequest(a: Actions, item: Snippet, kind: ActivityKind, profile: String? = null): WorkRequest {
    if (a.connection != null) return remoteRequest(a, kind, R.string.execution_command_warning) { session ->
        if (item.interpreter == Interpreter.Shell) session.prepareScriptAt(item.source, item.directory)
        else null
    }
    val integration = a.integration
    val request = TermuxRequest(if (item.interpreter == Interpreter.Python) "python3" else "sh",
        stdin = item.source, distro = profile, workingDirectory = item.directory.ifBlank { null })
    return WorkRequest(a.workspace, kind, R.string.execution_command_warning, {
        it.workspace in listOf("phone", "termux") && it.connection == null &&
            it.integration === integration && integration?.linked == true &&
            (profile == null || profile in integration.profiles)
    }) {
        if (request.validationError != null || integration == null) return@WorkRequest null
        PreparedWork(request.review) {
            val result = integration.executeReviewed(request)
            ExecutionOutput(result.stdout, result.stderr, result.exitCode?.toLong(), result.truncated, result.message)
        }
    }
}

@Composable
fun Console(a: Actions, name: String, initialTab: Int = 0) {
    var tab by rememberSaveable(a.workspace, initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 2)) }
    var source by remember { mutableStateOf("") }
    var cwd by remember { mutableStateOf("") }
    var profile by remember { mutableStateOf<String?>(null) }
    var review by remember { mutableStateOf<WorkRequest?>(null) }
    var output by remember { mutableStateOf<ExecutionOutput?>(null) }
    var edit by remember { mutableStateOf<Snippet?>(null) }
    var query by remember { mutableStateOf("") }
    var request by remember { mutableIntStateOf(0) }
    var error by remember { mutableIntStateOf(0) }
    val remote = a.connection != null
    val label = when {
        remote -> s(R.string.workspace_ssh, name)
        profile != null -> s(R.string.console_profile, profile.orEmpty())
        else -> s(R.string.termux)
    }
    val script = tab == 2
    val page = if (script) "scripts" else "commands"
    var book by remember(a.workspace, page, request) { mutableStateOf<SnippetBook?>(null) }
    var loadError by remember(a.workspace, page, request) { mutableStateOf(false) }
    LaunchedEffect(a.workspace, tab, request) {
        if (tab == 0 || a.preview) return@LaunchedEffect
        try {
            book = withContext(Dispatchers.IO) { SnippetBook.decode(readNotebook(a.workspace, page), script) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            loadError = true
        }
    }
    val validProfile = profile == null || profile in a.integration?.profiles.orEmpty()
    val available = if (remote) a.connection?.session != null else a.integration?.linked == true && validProfile
    fun reviewItem(item: Snippet) {
        error = when {
            !item.valid(script = script, saving = false) -> R.string.console_invalid
            !available -> R.string.execution_unavailable
            remote && item.interpreter != Interpreter.Shell -> R.string.console_python_local
            else -> 0
        }
        if (error == 0) {
            val kind = when (tab) {
                0 -> ActivityKind.Console
                1 -> ActivityKind.Command
                else -> ActivityKind.Script
            }
            review = snippetRequest(a, item, kind, profile)
        }
    }
    output?.let { result ->
        ExecutionResult(label, result) { output = null }
        return
    }
    review?.let { pending ->
        WorkReview(a, label, pending) { result -> output = result; review = null }
        return
    }
    val currentBook = book
    val currentEdit = edit
    if (currentEdit != null && currentBook != null) {
        SnippetEditor(a, label, currentBook, page, script, currentEdit, error, available, {
            error = 0
            edit = it
        }, { saved ->
            edit = null
            error = 0
            if (saved) request++
        }, ::reviewItem)
        return
    }
    val read = rememberTextImport(MAX_SCRIPT_BYTES, arrayOf("text/*", "application/x-sh", "application/octet-stream")) { text ->
        val item = Snippet.imported(text)
        require(item.valid(script = true, saving = false))
        if (script && book != null) { edit = item; error = 0 }
    }
    val labels = listOf(s(R.string.terminal), s(R.string.console_commands), s(R.string.scripts))
    ScreenScaffold(s(R.string.console_title), label, if (initialTab == 0) a.panel else a.back,
        leading = if (initialTab == 0) R.drawable.ic_terminal else R.drawable.ic_arrow_left,
        trailing = {
            IconButton({ a.go(Page.Logs) }) { Glyph(R.drawable.ic_list_tree, description = s(R.string.logs)) }
        }, scroll = false, actions = {
            if (tab == 0) {
                BottomActions(s(R.string.review_command), {
                    reviewItem(Snippet.blank().copy(source = source, directory = cwd))
                }, icon = R.drawable.ic_play, enabled = source.isNotBlank() && available)
            } else {
                BottomActions(s(if (script) R.string.console_new_script else R.string.console_new_command),
                    { edit = Snippet.blank(); error = 0 }, if (script) s(R.string.console_import) else null,
                    if (script) read else null, icon = R.drawable.ic_plus,
                    enabled = currentBook != null, secondaryEnabled = currentBook != null)
            }
        }) {
        val visible = remember(currentBook, query) { currentBook?.entries.orEmpty().filter { it.matches(query) } }
        val favorites = s(R.string.console_favorites)
        val other = s(R.string.console_other)
        val grouped = remember(visible, favorites, other) {
            visible.sortedByDescending { it.favorite }.groupBy {
                if (it.favorite) favorites else it.group.ifBlank { other }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                SegmentedTabs(labels, tab) { tab = it; query = ""; error = 0 }
                Spacer(Modifier.height(14.dp))
                if (!remote) RuntimeSelector(a, profile) { profile = it; error = 0 }
                else if (!available) Rows {
                    ListRow(R.drawable.ic_link, s(R.string.project_ssh_status), s(R.string.connect_first), Tone.Warn,
                        { a.go(Page.Overview) })
                }
                if (error != 0) WorkspaceNotice(s(R.string.execution_blocked), s(error), true)
            }
            if (tab == 0) {
                item {
                    Rows { FieldRow(s(R.string.console_folder), cwd, last = true, onValue = { cwd = it; error = 0 }) }
                    Spacer(Modifier.height(14.dp))
                    SourceField(source, false) { source = it; error = 0 }
                    Spacer(Modifier.height(14.dp))
                    Text(s(R.string.console_one_shot), style = Body, color = Muted)
                    Spacer(Modifier.height(14.dp))
                    if (!remote && a.integration?.linked == true) Rows {
                        ListRow(R.drawable.ic_terminal, s(R.string.console_interactive), s(R.string.console_interactive_hint),
                            Tone.Aqua, { a.go(if (profile == null) Page.Termux else Page.Proot) })
                    }
                }
            } else if (loadError) {
                item {
                    WorkspaceNotice(s(R.string.activity_failed), s(R.string.console_load_error), true)
                    BottomActions(s(R.string.retry), { request++ })
                }
            } else if (currentBook == null) {
                item { Text(s(if (a.preview) R.string.activity_unavailable else R.string.console_loading), style = Body, color = Muted) }
            } else {
                item {
                    ProjectSearch(query, s(if (script) R.string.console_find_script else R.string.console_find_command)) { query = it }
                    if (visible.isEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        WorkspaceNotice(s(if (script) R.string.console_no_scripts else R.string.console_no_commands),
                            s(if (currentBook.entries.isEmpty()) R.string.console_add_hint else R.string.activity_filter_hint))
                    }
                }
                grouped.forEach { (group, rows) ->
                    item { SectionHeader(group) }
                    items(rows, key = { it.id }) { item ->
                        Card(radius = 16) {
                            val detail = if (script) s(R.string.console_lines,
                                if (item.interpreter == Interpreter.Python) "Python 3" else "sh",
                                item.source.lineSequence().count()) else item.source
                            ListRow(if (script) R.drawable.ic_scroll_text else R.drawable.ic_terminal,
                                item.name, detail, if (item.favorite) Tone.Good else Tone.Info, { edit = item; error = 0 }) {
                                IconButton({ reviewItem(item) }, enabled = available) {
                                    Glyph(R.drawable.ic_play, if (available) Blue else Dim, 18, s(R.string.review_command))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RuntimeSelector(a: Actions, profile: String?, set: (String?) -> Unit) {
    val app = a.integration
    Rows {
        when {
            app?.linked != true -> ListRow(R.drawable.ic_link, s(R.string.link_termux), s(R.string.console_link_hint),
                Tone.Warn, { a.go(Page.Setup) })
            profile != null && profile !in app.profiles -> ListRow(R.drawable.ic_triangle_alert,
                s(R.string.console_profile_changed), s(R.string.termux), Tone.Warn, { set(null) })
            app.profiles.isEmpty() -> ListRow(R.drawable.ic_terminal, s(R.string.termux), s(R.string.console_proot_hint),
                Tone.Good, { a.go(Page.Proot) })
            else -> {
                val choices = listOf(s(R.string.termux)) + app.profiles
                val index = if (profile == null) 0 else app.profiles.indexOf(profile).let { if (it >= 0) it + 1 else -1 }
                FieldRow(s(R.string.run_with), choices.getOrNull(index) ?: s(R.string.console_profile_changed),
                    last = true, onClick = {
                        val next = (index + 1) % choices.size
                        val alias = app.profiles.getOrNull(next - 1)
                        if (alias != null) app.selectProfile(alias)
                        set(alias)
                    }) { Glyph(R.drawable.ic_arrow_right_left, Blue) }
            }
        }
    }
}
