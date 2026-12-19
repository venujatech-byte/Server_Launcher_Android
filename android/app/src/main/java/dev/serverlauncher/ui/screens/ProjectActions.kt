package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import uniffi.server_launcher_core.SavedServer
import uniffi.server_launcher_core.UnitAction

@Composable
internal fun ProjectActions(
    a: Actions, server: SavedServer, record: ProjectRecord?, refresh: Int, canRun: Boolean, settings: () -> Unit,
    editLinks: () -> Unit, edit: (SnippetBook, Snippet) -> Unit, review: (Snippet) -> Unit,
    manage: (UnitAction) -> Unit, header: @Composable () -> Unit
) {
    val export = rememberTextExport("application/json", "server-${server.port}.json")
    val unit = if (a.deviceWorkspace) null else projectUnit(record?.id)
    val library = readSnippets(a, "commands", refresh)
    val book = library?.getOrNull()
    val commands = remember(book, server.cwd) {
        book?.entries.orEmpty().filter { it.directory == server.cwd }.sortedByDescending { it.favorite }
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            header()
            if (unit != null) {
                SectionHeader(s(R.string.project_managed))
                if (canRun) Rows {
                    ListRow(R.drawable.ic_refresh_cw, s(R.string.service_restart), unit, Tone.Warn,
                        { manage(UnitAction.RESTART) })
                    ListRow(R.drawable.ic_power, s(R.string.service_stop), unit, Tone.Danger,
                        { manage(UnitAction.STOP) })
                } else Rows {
                    ListRow(R.drawable.ic_link, s(R.string.project_ssh_status), s(R.string.connect_first),
                        Tone.Warn, { a.go(Page.Overview) })
                }
                Spacer(Modifier.height(12.dp))
            }
            if (book != null) {
                SectionHeader(s(R.string.project_saved_actions), s(R.string.console_new_command)) {
                    edit(book, Snippet.blank().copy(directory = server.cwd))
                }
                Text(s(R.string.project_action_hint, server.cwd), style = Body, color = Muted)
            } else if (library?.isFailure == true) {
                WorkspaceNotice(s(R.string.activity_failed), s(R.string.console_load_error), true)
            } else Text(s(if (a.preview) R.string.activity_unavailable else R.string.console_loading), style = Body, color = Muted)
        }
        if (book != null) items(commands, key = { it.id }) { command ->
            SnippetRow(command, false, canRun, { edit(book, command) }, { review(command) })
        }
        item {
            Spacer(Modifier.height(12.dp))
            if (record?.failed == true) WorkspaceNotice(s(R.string.project_options), s(R.string.project_options_read_failed), true)
            if (record?.book != null) {
                SavedProjectLinks(record.options.links, edit = editLinks.takeIf { !a.preview && !a.covered })
                Rows {
                    ListRow(R.drawable.ic_settings, s(R.string.project_options),
                        s(if (a.deviceWorkspace) R.string.project_manage_group else R.string.project_manage_policy),
                        Tone.Info, settings)
                }
                Spacer(Modifier.height(12.dp))
            }
            Rows {
                ListRow(R.drawable.ic_list_tree, s(R.string.console_commands), s(R.string.project_all_commands), Tone.Aqua,
                    { a.go(Page.Commands) })
                ListRow(R.drawable.ic_terminal, s(R.string.open_terminal), s(R.string.project_run_adhoc), Tone.Info,
                    { a.go(Page.Console) })
                if (!a.deviceWorkspace) ListRow(R.drawable.ic_settings, s(R.string.services), s(R.string.service_loaded), Tone.Good,
                    { a.go(Page.Services) })
                if (!a.preview) ListRow(R.drawable.ic_file_text, s(R.string.project_export), s(R.string.project_export_hint), Tone.Violet, {
                    export(Json.encodeToString(ProjectFile(server.name, server.port.toInt(), server.cwd, server.command)))
                })
            }
        }
    }
}
