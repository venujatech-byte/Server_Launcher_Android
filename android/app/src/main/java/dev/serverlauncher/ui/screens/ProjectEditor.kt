package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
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
    var tab by remember { mutableIntStateOf(0) }
    var imported by remember { mutableStateOf(false) }
    val read = rememberTextImport(16 * 1024, arrayOf("application/json", "text/plain")) { data ->
        val file = parseProjectFile(data)
        name = file.name
        cwd = file.cwd
        port = file.port.toString()
        setLaunch(file.command)
        imported = true
        tab = 0
    }
    val save = {
        val number = port.toUShortOrNull()
        val item = number?.let { SavedServer(name.trim(), it, cwd.trim(), command.trim()) }
        when {
            number == null || number.toInt() == 0 || !projectNameValid(name.trim()) -> {
                error = R.string.project_basics_error
                tab = 0
            }
            a.servers.any { it.port == number && it.port != old?.port } -> {
                error = R.string.project_port_conflict
                tab = 0
            }
            a.preview -> error = R.string.activity_unavailable
            item == null || termuxSpec(item, false) == null -> {
                error = R.string.project_launch_error
                tab = 1
            }
            else -> a.saveServer(old?.port ?: 0u, item) { done(number.toInt()) }
        }
    }
    ScreenScaffold(s(if (old == null) R.string.add_server else R.string.edit_server), subtitle, cancel,
        actions = { BottomActions(s(R.string.save_server), save, s(R.string.cancel_run), cancel, icon = R.drawable.ic_check) }) {
        SegmentedTabs(listOf(s(R.string.project_basics), s(R.string.project_launch)), tab) { tab = it }
        Spacer(Modifier.height(16.dp))
        if (error != 0) WorkspaceNotice(s(R.string.project_check_input), s(error), true)
        if (imported) WorkspaceNotice(s(R.string.project_review_import), s(R.string.project_import_notice))
        if (tab == 0) {
            Rows {
                FieldRow(s(R.string.display_name), name, onValue = { name = it; error = 0 })
                FieldRow(s(R.string.port), port, last = true, onValue = {
                    if (it.length <= 5 && it.all { c -> c in '0'..'9' }) {
                        port = it
                        if (bindPort) command = loopbackLaunch(port).orEmpty()
                        error = 0
                    }
                })
            }
            Spacer(Modifier.height(16.dp))
            Rows {
                ListRow(R.drawable.ic_terminal, s(R.string.project_launch), command, onClick = { tab = 1 })
                if (!a.preview && old == null) ListRow(R.drawable.ic_file_text, s(R.string.project_import),
                    s(R.string.project_import_hint), Tone.Violet, read)
                else if (!a.preview && old != null) ListRow(R.drawable.ic_x, s(R.string.delete_server), old.name, Tone.Danger, { remove = true })
            }
        } else {
            Rows {
                FieldRow(s(R.string.relative_directory), cwd, onValue = { cwd = it; error = 0 })
                FieldRow(s(R.string.command), command, last = true, onValue = ::setLaunch)
            }
            Spacer(Modifier.height(16.dp))
            Text(s(R.string.project_launch_hint), style = Body, color = Muted)
            SectionHeader(s(R.string.project_templates))
            Rows {
                ListRow(R.drawable.ic_box, "npm", "npm start", Tone.Info, { setLaunch("npm start") })
                ListRow(R.drawable.ic_terminal, "Node.js", "node index.js", Tone.Good, { setLaunch("node index.js") })
                val python = loopbackLaunch(port)
                ListRow(R.drawable.ic_globe, s(R.string.project_python),
                    python ?: s(R.string.project_set_port), Tone.Violet,
                    { if (python == null) tab = 0 else setLaunch(python) })
            }
            Spacer(Modifier.height(16.dp))
            InfoBanner(Tone.Warn, s(R.string.project_command_notice), s(R.string.project_warning))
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
