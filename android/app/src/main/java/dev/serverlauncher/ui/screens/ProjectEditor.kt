package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.ProjectFile
import dev.serverlauncher.data.loopbackLaunch
import dev.serverlauncher.data.parseProjectFile
import dev.serverlauncher.data.projectNameValid
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.SavedServer
import uniffi.server_launcher_core.termuxSpec

private enum class ProjectEditorPane(val label: Int) {
    Basics(R.string.project_basics), Launch(R.string.project_launch), Options(R.string.project_editor_options_tab),
    Links(R.string.project_links),
}

@Composable
internal fun ProjectEditor(a: Actions, subtitle: String, old: SavedServer?, cancel: () -> Unit,
                           preset: ProjectFile? = null, done: (Int?) -> Unit) {
    var name by remember { mutableStateOf((old?.name ?: preset?.name).orEmpty()) }
    var cwd by remember { mutableStateOf(old?.cwd ?: preset?.cwd ?: if (a.deviceWorkspace) a.integration?.directory.orEmpty() else "") }
    var port by remember { mutableStateOf((old?.port?.toString() ?: preset?.port?.toString()).orEmpty()) }
    var command by remember { mutableStateOf(old?.command ?: preset?.command ?: "npm run dev") }
    var bindPort by remember { mutableStateOf(command == loopbackLaunch(port)) }
    var error by remember { mutableIntStateOf(0) }
    fun setLaunch(text: String) {
        command = text
        bindPort = text == loopbackLaunch(port)
        error = 0
    }
    var remove by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(ProjectEditorPane.Basics) }
    var imported by remember { mutableStateOf(false) }
    var settings by remember(a.workspace,old,a.covered) { mutableStateOf(false) }
    var metadataRefresh by remember(a.workspace,old) { mutableIntStateOf(0) }
    val metadataPane = tab == ProjectEditorPane.Options || tab == ProjectEditorPane.Links
    val record = if (metadataPane && old != null && !a.preview && !a.covered)
        projectRecord(a,old,metadataRefresh) else null
    val saved = record?.takeIf { it.id != null && it.book != null }
    if (settings && old != null && saved != null) {
        ProjectPreferences(a,old,saved) { changed ->
            settings = false
            if (changed) metadataRefresh++
        }
        return
    }
    if (tab == ProjectEditorPane.Links && old != null && saved != null) {
        ProjectLinksEditor(a, old, saved, subtitle, close = { changed ->
            if (changed) metadataRefresh++ else tab = ProjectEditorPane.Basics
        }, tabs = { enabled, leave ->
            SegmentedTabs(ProjectEditorPane.entries.map { s(it.label) }, tab.ordinal,
                if (enabled) { index: Int ->
                    val next = ProjectEditorPane.entries[index]
                    if (next != tab) leave { tab = next }
                } else null)
        })
        return
    }
    val read = rememberTextImport(16 * 1024, arrayOf("application/json", "text/plain")) { data ->
        val file = parseProjectFile(data)
        name = file.name
        cwd = file.cwd
        port = file.port.toString()
        setLaunch(file.command)
        imported = true
        tab = ProjectEditorPane.Basics
    }
    val save = {
        val number = port.toUShortOrNull()
        val item = number?.let { SavedServer(name.trim(), it, cwd.trim(), command.trim()) }
        when {
            number == null || number.toInt() == 0 || !projectNameValid(name.trim()) -> {
                error = R.string.project_basics_error
                tab = ProjectEditorPane.Basics
            }
            a.servers.any { it.port == number && it.port != old?.port } -> {
                error = R.string.project_port_conflict
                tab = ProjectEditorPane.Basics
            }
            a.preview -> error = R.string.activity_unavailable
            item == null || termuxSpec(item, false) == null -> {
                error = R.string.project_launch_error
                tab = ProjectEditorPane.Launch
            }
            else -> a.saveServer(old?.port ?: 0u, item) { done(number.toInt()) }
        }
    }
    val title = when (tab) {
        ProjectEditorPane.Basics -> if (old == null) R.string.add_server else R.string.edit_server
        ProjectEditorPane.Launch -> R.string.project_editor_launch_title
        ProjectEditorPane.Options -> R.string.project_editor_options_title
        ProjectEditorPane.Links -> R.string.project_links_title
    }
    ScreenScaffold(s(title),subtitle,cancel,scroll = false,actions = {
        if (metadataPane) BottomActions(s(R.string.project_editor_options_back),
            { tab = ProjectEditorPane.Basics },s(R.string.cancel_run),cancel,icon = R.drawable.ic_arrow_left)
        else BottomActions(s(R.string.save_server),save,s(R.string.cancel_run),cancel,icon = R.drawable.ic_check)
    }) {
        SegmentedTabs(ProjectEditorPane.entries.map { s(it.label) },tab.ordinal) { tab = ProjectEditorPane.entries[it] }
        Spacer(Modifier.height(12.dp))
        key(tab) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                if (error != 0 && !metadataPane)
                    WorkspaceNotice(s(R.string.project_check_input),s(error),true)
                if (imported && !metadataPane)
                    WorkspaceNotice(s(R.string.project_review_import),s(R.string.project_import_notice))
                when (tab) {
                    ProjectEditorPane.Basics -> {
                        Rows {
                            val template = when (command) {
                                loopbackLaunch(port) -> s(R.string.project_python)
                                "npm run dev", "npm start", "node index.js" -> command
                                else -> s(R.string.project_editor_custom_command)
                            }
                            FieldRow(s(R.string.project_editor_template),template,onClick = { tab = ProjectEditorPane.Launch }) {
                                Glyph(R.drawable.ic_chevron_right,Dim,16)
                            }
                            FieldRow(s(R.string.display_name),name,onValue = { name = it; error = 0 })
                            FieldRow(s(R.string.project_editor_command_type),s(R.string.project_editor_command_value))
                            FieldRow(s(R.string.port),port,last = true,onValue = {
                                if (it.length <= 5 && it.all { c -> c in '0'..'9' }) {
                                    port = it
                                    if (bindPort) command = loopbackLaunch(port).orEmpty()
                                    error = 0
                                }
                            })
                        }
                        if (!a.preview) {
                            Spacer(Modifier.height(12.dp))
                            Rows {
                                if (old == null) ListRow(R.drawable.ic_file_text,s(R.string.project_import),
                                    s(R.string.project_import_hint),Tone.Violet,read)
                                else ListRow(R.drawable.ic_x,s(R.string.delete_server),old.name,Tone.Danger,{ remove = true })
                            }
                        }
                    }
                    ProjectEditorPane.Launch -> {
                        Rows {
                            FieldRow(s(R.string.relative_directory),cwd,onValue = { cwd = it; error = 0 })
                            FieldRow(s(R.string.command),command,last = true,onValue = ::setLaunch)
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(s(R.string.project_launch_hint),style = Body,color = Muted)
                        SectionHeader(s(R.string.project_templates))
                        Rows {
                            ListRow(R.drawable.ic_box,"npm","npm start",Tone.Info,{ setLaunch("npm start") })
                            ListRow(R.drawable.ic_terminal,"Node.js","node index.js",Tone.Good,{ setLaunch("node index.js") })
                            val python = loopbackLaunch(port)
                            ListRow(R.drawable.ic_globe,s(R.string.project_python),
                                python ?: s(R.string.project_set_port),Tone.Violet,
                                { if (python == null) tab = ProjectEditorPane.Basics else setLaunch(python) })
                        }
                        Spacer(Modifier.height(14.dp))
                        InfoBanner(Tone.Warn,s(R.string.project_command_notice),s(R.string.project_warning))
                        Spacer(Modifier.height(12.dp))
                        Text(s(R.string.project_editor_command_scope),style = Body,color = Muted)
                    }
                    ProjectEditorPane.Links -> WorkspaceNotice(s(R.string.project_links_title), s(when {
                        old == null -> R.string.project_editor_saved_first
                        !a.preview && !a.covered && record == null -> R.string.project_checking
                        else -> R.string.project_editor_options_unavailable
                    }))
                    ProjectEditorPane.Options -> {
                        WorkspaceNotice(s(R.string.project_editor_options_title),s(when {
                            old == null -> R.string.project_editor_saved_first
                            !a.preview && !a.covered && record == null -> R.string.project_checking
                            saved == null -> R.string.project_editor_options_unavailable
                            else -> R.string.project_editor_separate_settings
                        }))
                        if (old != null && saved != null) Rows {
                            FieldRow(s(R.string.project_group),saved.options.group.ifEmpty { s(R.string.project_ungrouped) })
                            ListRow(R.drawable.ic_settings,s(R.string.project_editor_open_settings),
                                s(R.string.project_editor_settings_target,old.name,old.port.toInt()),
                                Tone.Info,{ settings = true })
                        }
                    }
                }
            }
        }
    }
    if (remove && old != null) AlertDialog(onDismissRequest = { remove = false }, containerColor = SurfaceColor,
        title = { Text(s(R.string.delete_server)) }, text = { Text(s(R.string.project_delete_notice, old.name)) },
        dismissButton = { TextButton({ remove = false }) { Text(s(R.string.cancel_run)) } },
        confirmButton = { TextButton({
            remove = false
            a.saveServer(old.port, null) { done(null) }
        }) { Text(s(R.string.delete_server), color = Red) } })
}
