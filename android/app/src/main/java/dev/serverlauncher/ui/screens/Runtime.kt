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
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.ActivityLog
import dev.serverlauncher.data.ActivityResultCode
import uniffi.server_launcher_core.distroShell
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import kotlinx.coroutines.launch
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

@Composable
fun Runtime(a: Actions, project: String = "–", proot: Boolean = false, content: @Composable ColumnScope.() -> Unit = {}) {
    val pending = a.back
    val app = a.integration
    val recheck = { a.go(Page.Setup) }
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf(false) }
    var shellSent by remember { mutableStateOf(false) }
    val selected = app?.selectedProfile
    val shell = remember(selected) { selected?.let { distroShell(it) } }
    var reviewShell by remember(selected) { mutableStateOf(false) }
    val runShell: () -> Unit = {
        if (app == null) pending()
        else if (!app.checkingProfiles && shell == null) scope.launch {
            app.refreshProfiles()
            ActivityLog.record(a.workspace, ActivityKind.Runtime,
                if (app.profileError == null) ActivityResultCode.Success else ActivityResultCode.Failed)
        }
        else if (!app.checkingProfiles && !shellSent) reviewShell = true
    }
    if (reviewShell && app != null && shell != null) AlertDialog(
        onDismissRequest = { reviewShell = false }, containerColor = SurfaceColor,
        title = { Text(s(R.string.linux_shell), color = Ink) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Text((listOf(shell.path) + shell.arguments).joinToString(" "), style = Mono, color = Ink)
            Spacer(Modifier.height(12.dp))
            Text(s(R.string.proot_warn), style = Body, color = Muted)
        } },
        confirmButton = { TextButton({
            reviewShell = false
            if (!shellSent && !app.checkingProfiles && app.selectedProfile == selected) {
                shellSent = app.foreground(shell)
                ActivityLog.record(a.workspace, ActivityKind.Runtime,
                    if (shellSent) ActivityResultCode.Started else ActivityResultCode.Failed)
                if (shellSent) a.back()
            }
        }) { Text(s(R.string.once)) } },
        dismissButton = { TextButton({ reviewShell = false }) { Text(s(R.string.cancel_run)) } },
    )
    ScreenScaffold(s(if (proot) R.string.linux_space else R.string.runtime_title),
        s(if (proot) R.string.termux_crumb else R.string.android_crumb), a.back,
        trailing = { IconButton(recheck) { Glyph(R.drawable.ic_settings, description = s(R.string.link_termux)) } },
        actions = {
            if (proot) BottomActions(s(when {
                app?.checkingProfiles == true -> R.string.checking
                app != null && shell == null -> R.string.refresh
                else -> R.string.linux_shell
            }), runShell, icon = R.drawable.ic_terminal)
            else BottomActions(s(R.string.open_termux), { app?.open() ?: pending() }, s(R.string.disconnect), {
                if (app == null) pending() else {
                    app.disconnect()
                    ActivityLog.record(a.workspace, ActivityKind.Runtime)
                    a.go(Page.Android)
                }
            }, icon = R.drawable.ic_external_link, secondaryIcon = R.drawable.ic_link)
        }) {
        SegmentedTabs(listOf(s(R.string.android), s(R.string.termux), s(R.string.proot)), if (proot) 2 else 1) {
            a.go(listOf(Page.Android,Page.Termux,Page.Proot)[it])
        }
        Spacer(Modifier.height(18.dp))
        if (proot) content() else {
            Card {
                ListRow(R.drawable.ic_terminal, s(R.string.termux), s(R.string.separate), Tone.Violet, large = true) {
                    StatusChip(s(R.string.ready), Tone.Violet)
                }
            }
            Spacer(Modifier.height(18.dp))
            SectionHeader(s(R.string.connection))
            Rows {
                ListRow(R.drawable.ic_shield, s(R.string.run_commands), s(R.string.permission), Tone.Good, recheck) {
                    Glyph(R.drawable.ic_check, Green)
                }
                ListRow(R.drawable.ic_circle_check, s(R.string.external), s(if (app == null) R.string.enabled else R.string.last_verified), Tone.Good, recheck) {
                    Glyph(R.drawable.ic_check, Green)
                }
                ListRow(R.drawable.ic_folder, s(R.string.workdir), if (app == null) project else app.directory.ifEmpty { "~" },
                    onClick = { if (app == null) pending() else choosing = true })
            }
            Spacer(Modifier.height(18.dp))
            InfoBanner(Tone.Info, s(R.string.review_each), s(R.string.review_detail))
        }
    }
    if (choosing && app != null) ProjectPicker(a, true, { choosing = false }) { app.directory = it }
}

@Composable
fun ProjectPicker(a: Actions, home: Boolean, close: () -> Unit, select: (String) -> Unit) {
    val projects = if (a.deviceWorkspace) a.servers.map { it.cwd } else emptyList()
    val paths = ((if (home) listOf("") else emptyList()) + projects).distinct()
    androidx.compose.material3.AlertDialog(onDismissRequest = close, containerColor = SurfaceColor,
        title = { Text(s(R.string.workdir),color = Ink) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            paths.forEach { path ->
                androidx.compose.material3.TextButton({ select(path); close() }) { Text(path.ifEmpty { "~" },color = Blue) }
            }
        } },
        confirmButton = { androidx.compose.material3.TextButton(close) { Text(s(R.string.cancel_run)) } })
}
