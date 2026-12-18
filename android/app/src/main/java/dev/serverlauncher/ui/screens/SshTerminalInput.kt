package dev.serverlauncher.ui.screens

import android.graphics.Typeface
import android.view.Gravity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.serverlauncher.R
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.TerminalKey

private class TerminalEditorHandle { var view: TerminalKeyboard? = null }

@Composable
internal fun TerminalInput(run: SshTerminalRun, focused: Boolean) {
    val editor = remember(run) { TerminalEditorHandle() }
    var submitRefused by remember(run) { mutableStateOf(false) }
    val keyboard = s(R.string.terminal_keyboard)
    val ink = Ink.toArgb()
    val dim = Dim.toArgb()
    val padding = with(LocalDensity.current) { 12.dp.roundToPx() }
    Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
        key(run) {
            AndroidView(
                factory = { context ->
                    TerminalKeyboard(context).apply {
                        typeface = Typeface.MONOSPACE
                        gravity = Gravity.CENTER_VERTICAL
                        editor.view = this
                    }
                },
                update = { view ->
                    view.text = keyboard
                    view.contentDescription = keyboard
                    view.setPadding(padding,0,padding,0)
                    view.setTextColor(if (focused) ink else dim)
                    view.ready = { focused && run.acceptsInput() }
                    view.textIn = { value -> run.text(value).also { if (it) submitRefused = false } }
                    view.keyIn = run::key
                },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).background(SurfaceColor)
            )
        }
        TerminalButton(run,TerminalKey.ENTER,"↵",focused,description = s(R.string.terminal_enter)) {
            submitRefused = editor.view?.accessoryEnter() != true
        }
    }
    // Termux-style fixed accessory rows, with named control keys only. No clipboard or modifier auto-fallback.
    Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
        TerminalButton(run,TerminalKey.ESCAPE,s(R.string.terminal_escape),focused,Modifier.weight(1f))
        TerminalLiteralKey(run,"/",focused,Modifier.weight(1f))
        TerminalLiteralKey(run,"-",focused,Modifier.weight(1f))
        TerminalButton(run,TerminalKey.HOME,s(R.string.terminal_home),focused,Modifier.weight(1f))
        TerminalButton(run,TerminalKey.UP,"↑",focused,Modifier.weight(1f),s(R.string.terminal_up))
        TerminalButton(run,TerminalKey.END,s(R.string.terminal_end),focused,Modifier.weight(1f))
        TerminalButton(run,TerminalKey.PAGE_UP,s(R.string.terminal_pgup),focused,Modifier.weight(1f),
            s(R.string.terminal_page_up))
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
        TerminalButton(run,TerminalKey.TAB,s(R.string.terminal_tab),focused,Modifier.weight(1f))
        TerminalButton(run,TerminalKey.INTERRUPT,"^C",focused,Modifier.weight(1f),s(R.string.terminal_interrupt))
        TerminalButton(run,TerminalKey.LEFT,"←",focused,Modifier.weight(1f),s(R.string.terminal_left))
        TerminalButton(run,TerminalKey.DOWN,"↓",focused,Modifier.weight(1f),s(R.string.terminal_down))
        TerminalButton(run,TerminalKey.RIGHT,"→",focused,Modifier.weight(1f),s(R.string.terminal_right))
        TerminalButton(run,TerminalKey.PAGE_DOWN,s(R.string.terminal_pgdn),focused,Modifier.weight(1f),
            s(R.string.terminal_page_down))
    }
    if (submitRefused) Text(s(R.string.terminal_input_unfinished),color = Orange,style = Small)
}

@Composable
private fun TerminalLiteralKey(run: SshTerminalRun, label: String, enabled: Boolean, modifier: Modifier) {
    TextButton({ run.text(label) },modifier.heightIn(min = 48.dp),enabled = enabled,
        contentPadding = PaddingValues(horizontal = 2.dp)) { Text(label,style = Small) }
}

@Composable
private fun TerminalButton(
    run: SshTerminalRun, value: TerminalKey, label: String, enabled: Boolean,
    modifier: Modifier = Modifier, description: String? = null, tap: () -> Unit = { run.key(value) },
) {
    TextButton(tap,modifier.heightIn(min = 48.dp)
        .then(if (description == null) Modifier else Modifier.semantics { contentDescription = description }),
        enabled = enabled,contentPadding = PaddingValues(horizontal = 4.dp)) {
        Text(label,style = Small)
    }
}
