package dev.serverlauncher.ui.screens

import uniffi.server_launcher_core.TerminalKey

/** Deliberate physical editing keys. Right/ambiguous Alt may be AltGr, not a terminal prefix. */
internal fun terminalHardwareEdit(
    codePoint: Int, ctrl: Boolean, alt: Boolean, leftAltOnly: Boolean, shift: Boolean, command: Boolean,
): Char? {
    if (shift || command || ctrl == alt || codePoint !in 'a'.code..'z'.code) return null
    val key = codePoint.toChar()
    return key.takeIf {
        if (ctrl) it in "abefkuw" else leftAltOnly && it in "bf"
    }
}

/** A modified horizontal arrow is one named key, never bare navigation. */
internal fun terminalHorizontalShortcut(
    right: Boolean, ctrl: Boolean, alt: Boolean, leftAltOnly: Boolean, shift: Boolean, command: Boolean,
): TerminalKey? = when {
    shift || command || ctrl == alt -> null
    ctrl -> if (right) TerminalKey.CTRL_RIGHT else TerminalKey.CTRL_LEFT
    leftAltOnly -> if (right) TerminalKey.ALT_RIGHT else TerminalKey.ALT_LEFT
    else -> null
}

/** A released modifier or changed view cannot turn a held chord into bare repeated arrows. */
internal class TerminalHorizontalHold {
    private var pressed = 0
    private var suppressed = 0

    fun plainDown(right: Boolean, repeated: Boolean, modified: Boolean): Boolean {
        val bit = if (right) 2 else 1
        if (!repeated) {
            pressed = pressed or bit
            suppressed = if (modified) suppressed or bit else suppressed and bit.inv()
        } else if (modified) suppressed = suppressed or bit
        return pressed and bit != 0 && suppressed and bit == 0
    }

    fun up(right: Boolean) {
        val keep = (if (right) 2 else 1).inv()
        pressed = pressed and keep
        suppressed = suppressed and keep
    }

    fun clear() { pressed = 0; suppressed = 0 }
}
