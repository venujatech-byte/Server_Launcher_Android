package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

@Composable
fun StartupSettings(a: Actions) {
    val preferences = a.preferences
    var start by remember { mutableStateOf(preferences.startPage) }
    var auto by remember { mutableStateOf(preferences.autoConnect) }
    var probe by remember { mutableStateOf(preferences.checkHosts) }
    val labels = stringArrayResource(R.array.nav)
    ScreenScaffold(s(R.string.launch_startup), s(R.string.settings), a.back,
        actions = { BottomActions(s(R.string.launch_apply), {
            preferences.startup(start, auto, probe)
            a.back()
        }) }) {
        SectionHeader(s(R.string.launch_start_page))
        SegmentedTabs(labels.toList(), initialPages.indexOf(start)) { start = initialPages[it] }
        Spacer(Modifier.height(16.dp))
        SectionHeader(s(R.string.launch_saved_hosts))
        Rows {
            ToggleRow(R.drawable.ic_link, s(R.string.launch_auto), s(R.string.launch_auto_detail), auto) { auto = it }
            ToggleRow(R.drawable.ic_activity, s(R.string.launch_check), s(R.string.launch_check_detail), probe) { probe = it }
        }
        Spacer(Modifier.height(16.dp))
        InfoBanner(Tone.Info, s(R.string.launch_foreground), s(R.string.launch_foreground_detail))
    }
}

@Composable
fun ShortcutSettings(a: Actions) {
    var names by remember { mutableStateOf(a.preferences.shortcuts) }
    val selected = names.mapNotNull { shortcutByName[it] }
    ScreenScaffold(s(R.string.launch_shortcuts), s(R.string.settings), a.back, actions = {
        BottomActions(s(R.string.launch_save_order), {
            a.preferences.updateShortcuts(names)
            a.back()
        }, s(R.string.launch_reset), { names = emptyList() })
    }) {
        InfoBanner(Tone.Info, s(R.string.launch_three), s(R.string.launch_shortcut_hint))
        if (selected.isNotEmpty()) {
            SectionHeader(s(R.string.quick_access))
            Rows {
                selected.forEachIndexed { index, item ->
                    val label = s(item.label)
                    ListRow(item.icon, label, s(R.string.launch_pos, index + 1)) {
                        if (index != 0) IconButton({
                            names = names.toMutableList().apply { add(index - 1, removeAt(index)) }
                        }) { Glyph(R.drawable.ic_arrow_up_right, Blue, description = s(R.string.launch_up, label)) }
                        IconButton({ names = names - item.page.name }) {
                            Glyph(R.drawable.ic_x, Red, description = s(R.string.launch_remove, label))
                        }
                    }
                }
            }
        }
        if (selected.size < 3) {
            SectionHeader(s(R.string.launch_choose))
            Rows {
                for (item in shortcutByName.values) if (item !in selected) {
                    ListRow(item.icon, s(item.label), s(R.string.launch_pin), onClick = {
                        if (names.size < 3 && item.page.name !in names) names = names + item.page.name
                    }) { Glyph(R.drawable.ic_plus, Blue) }
                }
            }
        }
    }
}
