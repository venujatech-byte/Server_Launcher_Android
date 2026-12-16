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
import dev.serverlauncher.data.Termux
import dev.serverlauncher.data.guestPath
import dev.serverlauncher.data.guestShell
import dev.serverlauncher.data.reviewedLine
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import kotlinx.coroutines.launch
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

internal suspend fun Termux.checkProfiles(workspace: String) {
    refreshProfiles()
    ActivityLog.record(workspace, ActivityKind.Runtime, when {
        !profilesChecked -> ActivityResultCode.Warning
        profileError != null -> ActivityResultCode.Failed
        else -> ActivityResultCode.Success
    })
}

@Composable
fun Runtime(a: Actions, project: String = "–", proot: Boolean = false,
            content: @Composable (String, () -> Unit) -> Unit = { _, _ -> }) {
    val pending = a.back
    val app = a.integration
    val recheck = { a.go(Page.Setup) }
    val scope = rememberCoroutineScope()
    val selected = app?.selectedProfile
    var choosing by remember(a.workspace, app, selected) { mutableStateOf(false) }
    var folder by remember(a.workspace, app, selected) { mutableStateOf("") }
    val shell = remember(selected, proot, folder, a.servers, a.deviceWorkspace) {
        selected?.takeIf { proot && a.deviceWorkspace }?.let { guestShell(it, folder, a.servers) }
    }
    val needsRefresh = app?.profiles?.isEmpty() == true
    var reviewShell by remember(a.workspace, app, shell) { mutableStateOf(false) }
    var sentToTermux by remember(a.workspace, app, shell) { mutableStateOf(false) }
    val runShell: () -> Unit = {
        if (app == null) pending()
        else if (!app.checkingProfiles && !a.covered) {
            if (needsRefresh) scope.launch { app.checkProfiles(a.workspace) }
            else if (shell != null) reviewShell = true
        }
    }
    if (reviewShell && app != null && shell != null) {
        val preview = reviewedLine(shell.path, shell.arguments) + "\n\n" + s(R.string.proot_warn)
        ConfirmOnce(s(R.string.linux_shell), preview, s(R.string.once), { reviewShell = false },
            enabled = !a.covered && app.linked && !app.checkingProfiles && app.selectedProfile == selected) {
            reviewShell = false
            val accepted = app.foreground(shell)
            ActivityLog.record(a.workspace, ActivityKind.Runtime,
                if (accepted) ActivityResultCode.Started else ActivityResultCode.Failed)
            sentToTermux = accepted
        }
    }
    if (sentToTermux && app != null)
        TermuxHandoff(app, !a.covered && app.linked) { sentToTermux = false }
    ScreenScaffold(s(if (proot) R.string.linux_space else R.string.runtime_title),
        s(if (proot) R.string.termux_crumb else R.string.android_crumb), a.back,
        trailing = { IconButton(recheck) { Glyph(R.drawable.ic_settings, description = s(R.string.link_termux)) } },
        actions = {
            if (proot) BottomActions(s(when {
                app?.checkingProfiles == true -> R.string.checking
                needsRefresh -> R.string.refresh
                else -> R.string.linux_shell
            }), runShell, icon = if (needsRefresh) R.drawable.ic_refresh_cw else R.drawable.ic_terminal,
                enabled = !a.covered && app?.checkingProfiles != true && (app == null || needsRefresh || shell != null))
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
        if (proot) content(folder) { choosing = true } else {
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
    if (choosing && app != null) ProjectPicker(a, true, { choosing = false }, guest = proot) {
        if (proot) folder = it else app.directory = it
    }
}

@Composable
fun ProjectPicker(a: Actions, home: Boolean, close: () -> Unit, guest: Boolean = false, select: (String) -> Unit) {
    val projects = if (a.deviceWorkspace) a.servers.map { it.cwd } else emptyList()
    val paths = ((if (home) listOf("") else emptyList()) + projects).distinct()
    AlertDialog(onDismissRequest = close, containerColor = SurfaceColor,
        title = { Text(s(R.string.workdir),color = Ink) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            paths.forEach { path ->
                TextButton({ select(path); close() }) { Text(if (guest) guestPath(path) ?: s(R.string.proot_home) else path.ifEmpty { "~" }, color = Blue) }
            }
        } },
        confirmButton = { TextButton(close) { Text(s(R.string.cancel_run)) } })
}
