package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.serverlauncher.R
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.TerminalKey

internal class TerminalEditorHandle {
    var view: TerminalKeyboard? = null
    val modifiers = TerminalModifiers()
    var notice by mutableIntStateOf(0)
}

@Composable
internal fun TerminalInputBridge(run: SshTerminalRun, focused: Boolean, editor: TerminalEditorHandle, modifier: Modifier) {
    AndroidView(
        factory = { context -> TerminalKeyboard(context).also { editor.view = it } },
        modifier = modifier,
        onReset = null,
        onRelease = { view -> if (editor.view === view) editor.view = null },
        update = { view ->
            view.ready = { focused && run.acceptsInput() }
            view.textIn = { value -> run.text(value).also { if (it) editor.notice = 0 } }
            view.entryResolved = {
                if (editor.notice == R.string.terminal_literal_pending ||
                    editor.notice == R.string.terminal_hardware_edit_pending) editor.notice = 0
            }
            view.hardwareEdit = { value,ctrl,alt ->
                run.modified(value,ctrl,alt).also { if (it) editor.notice = 0 }
            }
            view.hardwareEditPending = { editor.notice = R.string.terminal_hardware_edit_pending }
            view.keyIn = run::key
            view.modifiedLetter = { value ->
                editor.modifiers.consume(value) { ascii,ctrl,alt ->
                    focused && view.canSwitchTab() && run.modified(ascii,ctrl,alt)
                }
            }
            view.clearModifiers = editor.modifiers::clear
        },
    )
}

@Composable
internal fun TerminalInput(run: SshTerminalRun, focused: Boolean, editor: TerminalEditorHandle) {
    val modifiers = editor.modifiers
    DisposableEffect(editor) {
        onDispose { modifiers.clear(); editor.notice = 0 }
    }
    fun fixedKey(value: TerminalKey) { modifiers.clear(); run.key(value) }
    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.End,verticalAlignment = Alignment.CenterVertically) {
        val cell = Modifier.width(48.dp)
        TerminalKeyButton("^C",focused,cell,s(R.string.terminal_interrupt)) { fixedKey(TerminalKey.INTERRUPT) }
        TerminalKeyButton("⌫",focused,cell,s(R.string.terminal_erase)) {
            modifiers.clear()
            editor.view?.accessoryErase()
        }
        TerminalKeyButton("↵",focused,cell,s(R.string.terminal_enter)) {
            modifiers.clear()
            editor.notice = if (editor.view?.accessoryEnter() == true) 0 else R.string.terminal_input_unfinished
        }
    }
    TerminalExtraKeys(focused,modifiers,::fixedKey,{ value ->
        modifiers.clear()
        editor.notice = if (editor.view?.accessoryLiteral(value) == true) 0 else R.string.terminal_literal_pending
    },canArm = { focused && run.acceptsInput() && editor.view?.canSwitchTab() != false },
        letter = { editor.view?.modifiedLetter?.invoke(it) }, arrow = { right ->
            val result = modifiers.horizontal(right) { value, ctrl, alt ->
                editor.view?.accessoryModifiedHorizontal(value, ctrl, alt) == true
            }
            if (result != null) editor.notice = if (result) 0 else R.string.terminal_hardware_edit_pending
        })
    if (editor.notice != 0) Text(s(editor.notice),color = Orange,style = Small)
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
