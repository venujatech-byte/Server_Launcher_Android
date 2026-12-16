package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.reviewedLine
import dev.serverlauncher.data.savedProjectIn
import dev.serverlauncher.data.ActivityLog
import dev.serverlauncher.data.ActivityResultCode
import uniffi.server_launcher_core.SavedServer
import uniffi.server_launcher_core.distroSpec
import uniffi.server_launcher_core.termuxSpec
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

@Composable
fun Review(a: Actions, server: Server) {
    val app = a.integration
    var expanded by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var directory by remember(server) { mutableStateOf(server.directory) }
    var profile by remember(server) { mutableStateOf(if (a.preview) "Debian" else app?.selectedProfile) }
    if (choosing) ProjectPicker(a, false, { choosing = false }) { directory = it }
    val alias = profile
    val listed = directory == server.directory || a.servers.savedProjectIn(directory) != null
    val spec = remember(server, directory, alias, app?.profiles, listed) {
        val project = SavedServer(server.name, server.port.toUShort(), directory, server.command)
        when {
            app == null || !listed -> null
            alias == null -> termuxSpec(project, false)
            alias in app.profiles -> distroSpec(project, alias)
            else -> null // Never fall back to a direct Termux launch after a profile disappears.
        }
    }
    val context = LocalContext.current
    var expired by remember(spec) { mutableStateOf(false) }
    var sentToTermux by remember(a.workspace, app, spec) { mutableStateOf(false) }
    val (launch, retire) = reviewActions(spec, !a.covered, { expired = true }) {
        if (app == null) a.back()
        else if (spec == null) a.go(if (alias == null) Page.Home else Page.Proot)
        else {
            val sent = a.deviceWorkspace && app.foreground(spec)
            ActivityLog.record(a.workspace, ActivityKind.Project,
                if (sent) ActivityResultCode.Started else ActivityResultCode.Failed)
            sentToTermux = sent
            expired = true // A submitted review is never reusable.
        }
    }
    if (sentToTermux && app != null)
        TermuxHandoff(app, !a.covered && app.linked) { sentToTermux = false }
    val cancel = { retire(); a.back() }
    BackHandler(enabled = !expanded && !choosing && !sentToTermux, onBack = cancel)
    val command = spec?.let { reviewedLine(it.path, it.arguments) } ?: server.command
    val projectPath = if (alias != null && spec != null) "/root/$directory" else spec?.workdir
    val details = if (app == null) s(R.string.localhost, server.port)
        else s(R.string.port_detail, server.command.substringBefore(' '), server.port)
    val invalid = app != null && spec == null
    ScreenScaffold(s(R.string.review_command), s(R.string.termux_crumb), cancel,
        actions = {
            key(spec) {
                BottomActions(s(if (invalid) R.string.termux_recheck else R.string.once), launch,
                    s(R.string.cancel_run), cancel, icon = R.drawable.ic_play, enabled = !expired && !a.covered)
            }
        }) {
        Card { ListRow(server.icon, s(R.string.preview), s(R.string.saved_server, server.name), large = true) }
        Spacer(Modifier.height(18.dp))
        Rows {
            Box {
                val target = if (alias == null) s(R.string.termux) else s(R.string.proot_target, alias)
                FieldRow(s(R.string.run_with), target, onClick = { expanded = true }) { Glyph(R.drawable.ic_chevron_down, Blue) }
                DropdownMenu(expanded, { expanded = false }) {
                    DropdownMenuItem({ Text(s(R.string.termux)) }, { profile = null; expanded = false })
                    (app?.profiles ?: listOf("Debian")).forEach { name ->
                        DropdownMenuItem({ Text(s(R.string.proot_target, name)) }, {
                            profile = name
                            app?.selectProfile(name)
                            expanded = false
                        })
                    }
                    if (app != null) DropdownMenuItem({ Text(s(R.string.proot_profiles)) }, {
                        expanded = false
                        a.go(Page.Proot)
                    })
                }
            }
            FieldRow(s(R.string.directory), projectPath ?: directory, last = true,
                onClick = { if (app != null) choosing = true }) { Glyph(R.drawable.ic_folder, Blue) }
        }
        Spacer(Modifier.height(18.dp))
        if (expired) Text(s(R.string.execution_expired), color = Red, style = Body)
        else if (invalid) Text(s(R.string.termux_invalid_spec), color = Red, style = Body)
        else MonoBlock(s(R.string.command), listOf("$ " + command, details)) {
            if (!context.copySensitive(context.getString(R.string.command), command))
                android.widget.Toast.makeText(context, "Clipboard unavailable.", android.widget.Toast.LENGTH_SHORT).show()
        }
        Spacer(Modifier.height(18.dp))
        InfoBanner(Tone.Warn, s(R.string.one_run), s(if (app == null) R.string.one_run_body else R.string.project_warning))
    }
}
