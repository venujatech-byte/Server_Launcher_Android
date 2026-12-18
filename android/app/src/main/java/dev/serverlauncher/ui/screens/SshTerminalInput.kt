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

internal class TerminalEditorHandle { var view: TerminalKeyboard? = null }

@Composable
internal fun TerminalInput(run: SshTerminalRun, focused: Boolean, editor: TerminalEditorHandle) {
    var inputNotice by remember(run) { mutableIntStateOf(0) }
    val modifiers = remember(run) { TerminalModifiers() }
    DisposableEffect(run) { onDispose { modifiers.clear() } }
    fun fixedKey(value: TerminalKey) { modifiers.clear(); run.key(value) }
    fun letter(value: Char): Boolean? = modifiers.consume(value) { ascii,ctrl,alt ->
        focused && editor.view?.canSwitchTab() != false && run.modified(ascii,ctrl,alt)
    }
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
                    view.textIn = { value -> run.text(value).also { if (it) inputNotice = 0 } }
                    view.entryResolved = { if (inputNotice == R.string.terminal_literal_pending) inputNotice = 0 }
                    view.keyIn = run::key
                    view.modifiedLetter = ::letter
                    view.clearModifiers = modifiers::clear
                },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).background(SurfaceColor)
            )
        }
        val cell = Modifier.width(48.dp)
        TerminalKeyButton("^C",focused,cell,s(R.string.terminal_interrupt)) { fixedKey(TerminalKey.INTERRUPT) }
        TerminalKeyButton("⌫",focused,cell,s(R.string.terminal_erase)) {
            modifiers.clear()
            editor.view?.accessoryErase()
        }
        TerminalKeyButton("↵",focused,cell,s(R.string.terminal_enter)) {
            modifiers.clear()
            inputNotice = if (editor.view?.accessoryEnter() == true) 0 else R.string.terminal_input_unfinished
        }
    }
    TerminalExtraKeys(focused,modifiers,::fixedKey,{ value ->
        modifiers.clear()
        inputNotice = if (editor.view?.accessoryLiteral(value) == true) 0 else R.string.terminal_literal_pending
    },canArm = { focused && run.acceptsInput() && editor.view?.canSwitchTab() != false },
        letter = { letter(it) })
    if (inputNotice != 0) Text(s(inputNotice),color = Orange,style = Small)
}

@Composable
internal fun TerminalKeyButton(
    label: String, enabled: Boolean, modifier: Modifier = Modifier, description: String? = null,
    tap: () -> Unit,
) {
    TextButton(tap,modifier.heightIn(min = 48.dp)
        .then(if (description == null) Modifier else Modifier.semantics { contentDescription = description }),
        enabled = enabled,contentPadding = PaddingValues(horizontal = 3.dp)) {
        Text(label,style = Small,maxLines = 1)
    }
}
