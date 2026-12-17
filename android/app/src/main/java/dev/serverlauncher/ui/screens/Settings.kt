package dev.serverlauncher.ui.screens

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.ActivityLog
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

private data class Setting(val page: Page, val icon: Int, val label: Int, val detail: Int, val tone: Tone)

@Composable
fun Settings(a: Actions) {
    var query by remember { mutableStateOf("") }
    val groups = remember {
        listOf(
            R.string.opt_personal to listOf(
                Setting(Page.Appearance, R.drawable.ic_palette, R.string.appearance, R.string.opt_theme, Tone.Violet),
                Setting(Page.Startup, R.drawable.ic_power, R.string.launch_startup, R.string.launch_start_page, Tone.Good),
                Setting(Page.Shortcuts, R.drawable.ic_layout_grid, R.string.launch_shortcuts, R.string.launch_three, Tone.Info),
                Setting(Page.Keyboard, R.drawable.ic_terminal, R.string.opt_keys, R.string.opt_key_detail, Tone.Aqua)
            ),
            R.string.opt_data to listOf(
                Setting(Page.Security, R.drawable.ic_lock, R.string.opt_security, R.string.opt_protection, Tone.Good),
                Setting(Page.Backups, R.drawable.ic_database, R.string.opt_backup, R.string.opt_archives, Tone.Info),
                Setting(Page.Desktop, R.drawable.ic_monitor, R.string.desktop, R.string.opt_viewers, Tone.Violet),
                Setting(Page.LogSettings, R.drawable.ic_list_tree, R.string.logs, R.string.opt_log_history, Tone.Aqua)
            ),
            R.string.opt_help to listOf(
                Setting(Page.Diagnostics, R.drawable.ic_activity, R.string.opt_diagnostics, R.string.opt_diagnostics_detail, Tone.Warn),
                Setting(Page.About, R.drawable.ic_info, R.string.opt_about, R.string.opt_details, Tone.Info)
            )
        )
    }
    val options = a.preferences.appearance
    val summary = stringArrayResource(R.array.opt_themes)[options.theme] +
        " · " + (options.customAccent?.accentHex() ?: stringArrayResource(R.array.opt_accents)[options.accent])
    ScreenScaffold(s(R.string.settings), s(R.string.opt_device), a.back) {
        SearchField(query, s(R.string.opt_find), { query = it.take(80) })
        var matches = false
        groups.forEach { (heading, entries) ->
            val filtered = entries.filter { item ->
                s(item.label).contains(query.trim(), true) || s(item.detail).contains(query.trim(), true) ||
                    item.page == Page.Appearance && summary.contains(query.trim(), true)
            }
            if (filtered.isNotEmpty()) {
                matches = true
                SectionHeader(s(heading))
                Rows {
                    filtered.forEach { item ->
                        ListRow(item.icon, s(item.label), if (item.page == Page.Appearance) summary else s(item.detail),
                            item.tone, { a.go(item.page) })
                    }
                }
            }
        }
        if (!matches) Text(s(R.string.opt_missing), Modifier.padding(12.dp), style = Body, color = Muted)
    }
}

@Composable
fun AppearanceSettings(a: Actions) {
    val prefs = a.preferences
    val choice = prefs.appearance
    fun apply(next: Appearance) {
        prefs.appearance(next)
        if (!a.preview) ActivityLog.record(a.workspace, ActivityKind.Settings)
    }
    ScreenScaffold(s(R.string.appearance), s(R.string.settings), a.back, actions = {
        BottomActions(s(R.string.launch_apply), a.back, s(R.string.opt_reset), { apply(Appearance()) })
    }) {
        SafeSettingsCaptureButton(a,SafeSettingsScreen.Appearance)
        AppearancePresets(choice,::apply) {
            CustomAccentEditor(choice.customAccent) { apply(choice.copy(customAccent = it)) }
        }
    }
}

/** Capture reuses this preset layout with no callbacks or custom editor. */
@Composable
internal fun AppearancePresets(choice: Appearance, apply: ((Appearance) -> Unit)?,
                               customize: @Composable () -> Unit = {}) {
    SectionHeader(s(R.string.opt_theme))
    SegmentedTabs(stringArrayResource(R.array.opt_themes).toList(),choice.theme,
        apply?.let { use -> { index -> use(choice.copy(theme = index)) } })
    SectionHeader(s(R.string.opt_accent))
    val accents = stringArrayResource(R.array.opt_accents).toList()
    val available = if (Build.VERSION.SDK_INT >= 31) accents else accents.take(3)
    val labels = if (choice.theme > FOLLOW_ANDROID_THEME) listOf(s(R.string.opt_theme_accent)) + available.drop(1) else available
    SegmentedTabs(labels,if (choice.customAccent == null) choice.accent else -1,
        apply?.let { use -> { index -> use(choice.copy(accent = index,customAccent = null)) } })
    customize()
    SectionHeader(s(R.string.opt_size))
    SegmentedTabs(stringArrayResource(R.array.opt_sizes).toList(),choice.size,
        apply?.let { use -> { index -> use(choice.copy(size = index)) } })
    Text(s(R.string.opt_size_detail),Modifier.padding(vertical = 12.dp),color = Dim,style = Body)
    Card {
        ListRow(R.drawable.ic_smartphone,s(R.string.opt_preview),s(R.string.opt_device),Tone.Info) {
            Glyph(R.drawable.ic_circle_check,Green)
        }
    }
}
