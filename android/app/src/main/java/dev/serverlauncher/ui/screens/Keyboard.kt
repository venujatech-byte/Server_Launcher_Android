package dev.serverlauncher.ui.screens

import android.view.KeyEvent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*

internal val keyPages = mapOf(
    KeyEvent.KEYCODE_1 to Page.Home, KeyEvent.KEYCODE_2 to Page.Servers,
    KeyEvent.KEYCODE_3 to Page.Console, KeyEvent.KEYCODE_4 to Page.Docker,
    KeyEvent.KEYCODE_5 to Page.System, KeyEvent.KEYCODE_6 to Page.Apps, KeyEvent.KEYCODE_K to Page.Quick,
    KeyEvent.KEYCODE_COMMA to Page.Settings
)

@Composable
fun KeyboardShortcuts(a: Actions) {
    ScreenScaffold(s(R.string.opt_keys), s(R.string.settings), a.back) {
        SafeSettingsCaptureButton(a,SafeSettingsScreen.Keyboard)
        KeyboardShortcutGuide()
    }
}

@Composable
internal fun KeyboardShortcutGuide() {
    val names = stringArrayResource(R.array.nav).toList() + s(R.string.quick_launch) + s(R.string.settings)
    val keys = listOf("1", "2", "3", "4", "5", "6", "K", ",")
    InfoBanner(dev.serverlauncher.ui.theme.Tone.Info, s(R.string.opt_nav), s(R.string.opt_control_hint), R.drawable.ic_terminal)
    Spacer(Modifier.height(14.dp))
    KeyValueCard(*names.mapIndexed { index, label -> label to s(R.string.opt_ctrl, keys[index]) }.toTypedArray())
}
