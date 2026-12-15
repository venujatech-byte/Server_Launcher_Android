package dev.serverlauncher.data

/** Native verification remains authoritative. Reject malformed input locally
 * before requesting a device challenge or consuming a one-use review. */
internal fun recoveryKeyShape(input: CharSequence): Boolean {
    if (input.length !in 32..64) return false
    var digits = 0
    for (ch in input) when (ch) {
        in '0'..'9', in 'A'..'F', in 'a'..'f' -> digits++
        ' ', '-' -> Unit
        else -> return false
    }
    return digits == 32
}

/** Only borrowed glyphs; the renderer must use them synchronously. */
internal fun renderRecoveryRows(code: ByteArray, draw: (Int, CharArray) -> Unit) {
    require(code.size == 32 && code.all { it.toInt().toChar() in "0123456789ABCDEF" })
    val row = CharArray(19) { ' ' }
    try {
        for (line in 0..1) {
            for (i in 0..15) row[i + i / 4] = code[line * 16 + i].toInt().toChar()
            draw(line, row)
        }
    } finally {
        row.fill('\u0000')
    }
}
