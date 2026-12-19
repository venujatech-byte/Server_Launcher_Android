package dev.serverlauncher.ui.screens

internal data class RenderedTerminalRow(val text: String, val colors: List<TerminalPaintRange>) {
    override fun toString() = "RenderedTerminalRow"
}

/** Progress for complete ASCII lines in the bounded transcript, not a VT grid. A host CR
 * returns to column zero; later host text overwrites those columns without erasing the rest.
 * Tabbed/non-ASCII lines lack dependable cell widths, so preserve their text in receive order.
 * A truncated ASCII line can resume at the first observed return, without inventing its suffix.
 * No output changes the keyboard, clipboard or SSH input path. */
internal fun terminalCarriageReturns(
    text: String, colors: List<TerminalPaintRange>, firstLineComplete: Boolean,
): RenderedTerminalRow {
    val source = if (colors.isEmpty()) null else ByteArray(text.length).apply {
        for (range in colors) fill(range.palette.toByte(),range.start,range.end)
    }
    val palette = if (source == null) null else ByteArray(text.length)
    val result = StringBuilder(text.length)
    var from = 0
    var complete = firstLineComplete
    while (from < text.length) {
        val newline = text.indexOf('\n',from)
        val end = if (newline < 0) text.length else newline
        val start = result.length
        var cursor = start
        val canRewrite = (from until end).all { text[it] in ' '..'~' || text[it] == '\r' }
        var dropUnplacedTail = false
        for (at in from until end) {
            val ch = text[at]
            if (ch == '\r') {
                if (canRewrite) {
                    cursor = start
                    // Keep the old display until the host actually writes at column zero.
                    dropUnplacedTail = !complete
                }
                continue
            }
            if (dropUnplacedTail) {
                result.delete(start,result.length)
                complete = true
                dropUnplacedTail = false
            }
            if (cursor == result.length) result.append(ch) else result[cursor] = ch
            if (palette != null && source != null) palette[cursor] = source[at]
            cursor++
        }
        if (newline < 0) break
        if (palette != null && source != null) palette[result.length] = source[newline]
        result.append('\n')
        from = newline + 1
        complete = true
    }
    val ranges = if (palette == null) emptyList() else buildList {
        var start = 0
        var color: Byte = 0
        for (at in 0..result.length) {
            val value = if (at == result.length) 0.toByte() else palette[at]
            if (value == color) continue
            if (color != 0.toByte()) add(TerminalPaintRange(start,at,color.toInt()))
            start = at
            color = value
        }
    }
    return RenderedTerminalRow(result.toString(),ranges)
}
