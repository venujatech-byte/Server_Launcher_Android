package dev.serverlauncher.ui.screens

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
