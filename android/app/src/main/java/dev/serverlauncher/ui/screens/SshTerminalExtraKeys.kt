package dev.serverlauncher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.ui.theme.Selected
import dev.serverlauncher.ui.theme.SurfaceColor
import uniffi.server_launcher_core.TerminalKey

/** A local, ephemeral modifier. Nothing is sent until a separate, explicit letter gesture. */
internal class TerminalModifiers {
    var ctrl by mutableStateOf(false)
        private set
    var alt by mutableStateOf(false)
        private set
    val armed get() = ctrl || alt

    fun toggle(control: Boolean) {
        if (control) ctrl = !ctrl else alt = !alt
    }

    fun clear() { ctrl = false; alt = false }

    fun consume(letter: Char, send: (Char,Boolean,Boolean) -> Boolean): Boolean? =
        consume { control, alternate ->
            (letter in 'A'..'Z' || letter in 'a'..'z') && send(letter, control, alternate)
        }

    fun horizontal(right: Boolean, send: (Boolean,Boolean,Boolean) -> Boolean): Boolean? =
        consume { control, alternate -> control != alternate && send(right, control, alternate) }

    private fun consume(send: (Boolean,Boolean) -> Boolean): Boolean? {
        if (!armed) return null
        val control = ctrl
        val alternate = alt
        clear()
        return send(control, alternate)
    }
}

private val terminalLetters = ('A'..'Z').toList()

@Composable
internal fun TerminalExtraKeys(
    enabled: Boolean, modifiers: TerminalModifiers, key: (TerminalKey) -> Unit,
    literal: (String) -> Unit, canArm: () -> Boolean, letter: (Char) -> Unit, arrow: (Boolean) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().background(SurfaceColor)) {
        val cell = Modifier.width(maxOf(48.dp,maxWidth / 7f))
        val scroll = rememberScrollState()
        val first: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TerminalKeyButton(s(R.string.terminal_escape),enabled,cell) { key(TerminalKey.ESCAPE) }
                TerminalKeyButton("/",enabled,cell) { literal("/") }
                TerminalKeyButton("-",enabled,cell) { literal("-") }
                TerminalKeyButton(s(R.string.terminal_home),enabled,cell) { key(TerminalKey.HOME) }
                TerminalKeyButton("↑",enabled,cell,s(R.string.terminal_up)) { key(TerminalKey.UP) }
                TerminalKeyButton(s(R.string.terminal_end),enabled,cell) { key(TerminalKey.END) }
                TerminalKeyButton(s(R.string.terminal_pgup),enabled,cell,s(R.string.terminal_page_up)) { key(TerminalKey.PAGE_UP) }
            }
        }
        val leading: @Composable () -> Unit = {
            TerminalKeyButton(s(R.string.terminal_tab),enabled,cell) { key(TerminalKey.TAB) }
            ModifierKey(true,modifiers,enabled,cell,canArm)
            ModifierKey(false,modifiers,enabled,cell,canArm)
        }
        if (modifiers.armed) Column {
            Box(Modifier.horizontalScroll(scroll)) { first() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                leading()
                // Replace the remaining keys in this row rather than shrinking the terminal viewport.
                LazyRow(Modifier.weight(1f)) {
                    if (modifiers.ctrl != modifiers.alt) {
                        item(key = "modified-left") {
                            TerminalKeyButton("←", enabled, Modifier.width(48.dp),
                                s(R.string.terminal_modified_arrow,
                                    s(if (modifiers.ctrl) R.string.terminal_ctrl else R.string.terminal_alt),
                                    s(R.string.terminal_left))) { arrow(false) }
                        }
                        item(key = "modified-right") {
                            TerminalKeyButton("→", enabled, Modifier.width(48.dp),
                                s(R.string.terminal_modified_arrow,
                                    s(if (modifiers.ctrl) R.string.terminal_ctrl else R.string.terminal_alt),
                                    s(R.string.terminal_right))) { arrow(true) }
                        }
                    }
                    items(terminalLetters,key = { it.code }) { value ->
                        TerminalKeyButton(value.toString(),enabled,Modifier.width(48.dp),
                            s(R.string.terminal_modified_letter,value.toString())) { letter(value.lowercaseChar()) }
                    }
                }
            }
        } else Column(Modifier.horizontalScroll(scroll)) {
            first()
            Row(verticalAlignment = Alignment.CenterVertically) {
                leading()
                TerminalKeyButton("←",enabled,cell,s(R.string.terminal_left)) { key(TerminalKey.LEFT) }
                TerminalKeyButton("↓",enabled,cell,s(R.string.terminal_down)) { key(TerminalKey.DOWN) }
                TerminalKeyButton("→",enabled,cell,s(R.string.terminal_right)) { key(TerminalKey.RIGHT) }
                TerminalKeyButton(s(R.string.terminal_pgdn),enabled,cell,s(R.string.terminal_page_down)) { key(TerminalKey.PAGE_DOWN) }
            }
        }
    }
}

@Composable
private fun ModifierKey(
    control: Boolean, modifiers: TerminalModifiers, enabled: Boolean, cell: Modifier, canArm: () -> Boolean,
) {
    val on = if (control) modifiers.ctrl else modifiers.alt
    val label = s(if (control) R.string.terminal_ctrl else R.string.terminal_alt)
    TerminalKeyButton(label,enabled,cell.then(if (on) Modifier.background(Selected) else Modifier)
        .semantics { selected = on }) {
        if (on || canArm()) modifiers.toggle(control)
    }
}
