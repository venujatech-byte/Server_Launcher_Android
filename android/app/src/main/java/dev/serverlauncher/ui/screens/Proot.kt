package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.MAX_GUEST_ALIAS
import dev.serverlauncher.data.guestPath
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun Proot(a: Actions, project: String?) = Runtime(a, proot = true) { folder, choose ->
    val app = a.integration
    val scope = rememberCoroutineScope()
    val selected = app?.selectedProfile
    Card {
        ListRow(R.drawable.ic_box, selected ?: s(if (app == null) R.string.debian_title else R.string.proot),
            s(R.string.proot_sub), Tone.Violet, large = true, wrapTitle = selected != null) {
            if (app == null && project != null || selected != null) StatusChip(s(R.string.installed), Tone.Violet)
        }
    }
    Spacer(Modifier.height(18.dp))
    if (app != null) {
        SectionHeader(s(R.string.proot_profiles), s(if (app.checkingProfiles) R.string.checking else R.string.refresh)) {
            if (!app.checkingProfiles && !a.covered) scope.launch { app.checkProfiles(a.workspace) }
        }
        Text(s(R.string.proot_check), style = Body, color = Muted)
        app.profileError?.let { Text(it, style = Body, color = Red) }
        if (app.listedProfiles.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Rows {
                app.listedProfiles.forEach { alias ->
                    if (alias.length > MAX_GUEST_ALIAS) {
                        ListRow(R.drawable.ic_box, alias, s(R.string.proot_name_too_long, MAX_GUEST_ALIAS),
                            Tone.Warn, wrapTitle = true)
                    } else ListRow(R.drawable.ic_box, alias, s(R.string.proot_sub), Tone.Violet,
                        { app.selectProfile(alias) }, wrapTitle = true) {
                        if (selected == alias) Glyph(R.drawable.ic_check, Green)
                        else Glyph(R.drawable.ic_chevron_right)
                    }
                }
            }
        } else if (app.profilesChecked && !app.checkingProfiles && app.profileError == null) {
            Text(s(R.string.not_installed), style = Body, color = Muted)
        }
        Spacer(Modifier.height(18.dp))
    }
    if (selected != null || app == null) {
        KeyValueCard(s(if (app == null) R.string.arch else R.string.phone_arch) to
            android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty().uppercase(),
            s(R.string.account) to s(if (app == null) R.string.project_user else R.string.proot_guest),
            s(R.string.network) to s(R.string.android_host))
        val path = if (app != null) guestPath(folder) ?: s(R.string.proot_home)
            else project?.let { "/home/dev/" + it.lowercase() } ?: "–"
        Rows {
            val editable = app != null && a.deviceWorkspace && (a.servers.isNotEmpty() || folder.isNotEmpty())
            ListRow(R.drawable.ic_folder, s(R.string.workspace), path, onClick = if (editable) choose else null)
        }
        if (folder.isNotEmpty() && a.servers.none { it.cwd == folder })
            Text(s(R.string.termux_invalid_spec), color = Red, style = Body)
        Spacer(Modifier.height(18.dp))
    }
    InfoBanner(Tone.Warn, s(R.string.user_space), s(R.string.proot_warn), R.drawable.ic_info)
    Spacer(Modifier.height(18.dp))
    Rows { ListRow(R.drawable.ic_server, s(R.string.select_linux), s(R.string.manage_ssh), onClick = a.panel) }
}
