package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.ProjectLink
import dev.serverlauncher.data.ProjectOptions
import dev.serverlauncher.data.projectLinkAllowed
import dev.serverlauncher.data.projectNameValid
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.SavedServer

private class ProjectLinkDraft(title: String = "", address: String = "") {
    var title by mutableStateOf(title)
    var address by mutableStateOf(address)
}

@Composable
internal fun ProjectLinksEditor(
    a: Actions, server: SavedServer, record: ProjectRecord, subtitle: String,
    close: (Boolean) -> Unit,
    tabs: @Composable (enabled: Boolean, leave: (() -> Unit) -> Unit) -> Unit = { _, _ -> },
    persist: suspend (ProjectOptions) -> Unit = { saveProjectOptions(a.workspace, server.port, record, it) },
) = key(a.workspace, server, record.id, record.book?.original) {
    val original = record.options.links
    val drafts = remember { original.map { ProjectLinkDraft(it.label, it.url) }.toMutableStateList() }
    var index by remember { mutableIntStateOf(if (drafts.isEmpty()) -1 else 0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    var discard by remember { mutableStateOf<(() -> Unit)?>(null) }
    val scope = rememberCoroutineScope()
    val allowed by rememberUpdatedState(!a.preview && !a.covered && record.id != null && record.book != null)
    fun dirty() = drafts.map { it.title to it.address } != original.map { it.label to it.url }
    fun leave(next: () -> Unit) {
        if (busy) return
        if (dirty()) discard = next else next()
    }
    fun save() {
        if (busy || !allowed || !dirty()) return
        val changed = try {
            record.options.copy(links = drafts.map { ProjectLink(it.title.trim(), it.address.trim()) })
        } catch (_: IllegalArgumentException) {
            error = R.string.project_links_invalid
            return
        }
        busy = true
        scope.launch {
            try {
                persist(changed)
                close(true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = R.string.project_options_failed
            } finally {
                busy = false
            }
        }
    }
    val cancel = { leave { close(false) } }
    BackHandler { cancel() }
    ScreenScaffold(s(R.string.project_links_title), subtitle, cancel, scroll = false, actions = {
        BottomActions(s(R.string.project_links_save), ::save, s(R.string.cancel_run), cancel,
            icon = R.drawable.ic_check, enabled = allowed && !busy && dirty(), secondaryEnabled = !busy)
    }) {
        tabs(!busy, ::leave)
        Spacer(Modifier.height(12.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (error != 0) WorkspaceNotice(s(R.string.project_check_input), s(error), true)
            if (busy) {
                Text(s(R.string.project_writing), style = Body, color = Muted)
                return@Column
            }
            drafts.getOrNull(index)?.let { link ->
                Rows {
                    FieldRow(s(R.string.project_link_name), link.title, onValue = {
                        if (it.length <= 100) { link.title = it; error = 0 }
                    })
                    FieldRow(s(R.string.project_link_url), link.address, last = true, onValue = {
                        if (it.length <= 512) { link.address = it; error = 0 }
                    }) {
                        IconButton({
                            drafts.remove(link)
                            index = index.coerceAtMost(drafts.lastIndex)
                            error = 0
                        }) { Glyph(R.drawable.ic_x, Red, 18, s(R.string.project_remove_link, index + 1)) }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            Text(s(R.string.project_link_hint), style = Body, color = Muted)
            SectionHeader(s(R.string.project_links_saved), if (drafts.size < 8) s(R.string.project_add_link) else null) {
                if (drafts.size < 8) {
                    drafts.add(ProjectLinkDraft())
                    index = drafts.lastIndex
                    error = 0
                }
            }
            if (drafts.isEmpty()) Text(s(R.string.project_links_empty), style = Body, color = Muted)
            else Rows {
                drafts.forEachIndexed { i, link ->
                    val target = link.address.trim().takeIf(::projectLinkAllowed)
                    val title = link.title.trim().takeIf(::projectNameValid) ?: s(R.string.project_links_untitled)
                    ListRow(R.drawable.ic_file_text, title,
                        target?.removePrefix("https://")?.substringBefore('/') ?: s(R.string.project_links_unfinished),
                        if (i == index) Tone.Good else Tone.Info, { index = i }) {
                        Glyph(if (i == index) R.drawable.ic_check else R.drawable.ic_chevron_right, Dim, 16)
                    }
                }
            }
        }
    }
    discard?.let { next ->
        AlertDialog(onDismissRequest = { discard = null }, containerColor = SurfaceColor,
            title = { Text(s(R.string.project_links_discard)) },
            dismissButton = { TextButton({ discard = null }) { Text(s(R.string.project_links_keep_editing)) } },
            confirmButton = { TextButton({ discard = null; next() }) { Text(s(R.string.project_links_discard_action)) } })
    }
}
