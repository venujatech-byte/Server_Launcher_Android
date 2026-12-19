package dev.serverlauncher.ui.screens

internal data class TerminalPaintRange(val start: Int, val end: Int, val palette: Int)

internal data class TerminalChunk(
    val index: Long, val text: String, val colors: List<TerminalPaintRange> = emptyList(),
) {
    override fun toString() = "TerminalChunk"
}

internal fun checkedTerminalColors(text: String, colors: List<TerminalPaintRange>): List<TerminalPaintRange> {
    if (colors.size > 64) return emptyList()
    var previous = 0
    fun boundary(index: Int) = index == 0 || index == text.length ||
        !(text[index].isLowSurrogate() && text[index - 1].isHighSurrogate())
    for (color in colors) {
        if (color.palette !in 1..16 || color.start < previous || color.end <= color.start ||
            color.end > text.length || !boundary(color.start) || !boundary(color.end)) return emptyList()
        previous = color.end
    }
    return colors
}

/** An LF-aligned display block. Copies text only when composed, never the whole retained stream. */
internal data class TerminalRow(
    val key: Long, private val slices: List<TerminalSlice>, private val firstLineComplete: Boolean,
) {
    fun render(): RenderedTerminalRow {
        val text = text()
        val colors = colors()
        return if ('\r' in text) terminalCarriageReturns(text,colors,firstLineComplete)
        else RenderedTerminalRow(text,colors)
    }

    private fun text(): String {
        val single = slices.singleOrNull()
        if (single != null) return single.source.substring(single.start,single.end)
        return buildString(slices.sumOf { it.end - it.start }) {
            for (slice in slices) append(slice.source,slice.start,slice.end)
        }
    }

    private fun colors(): List<TerminalPaintRange> = buildList {
        var offset = 0
        for (slice in slices) {
            for (color in slice.colors) {
                val first = maxOf(color.start,slice.start)
                val last = minOf(color.end,slice.end)
                if (first < last) add(TerminalPaintRange(
                    offset + first - slice.start,offset + last - slice.start,color.palette,
                ))
            }
            offset += slice.end - slice.start
        }
    }

    override fun toString() = "TerminalRow"
}

internal data class TerminalSlice(val source: String, val start: Int, val end: Int, val colors: List<TerminalPaintRange>) {
    override fun toString() = "TerminalSlice"
}

/** Network packets are not lines. Adjacent blocks already draw on separate lines, so drop
 * only the LF that separates them. At most two slices refer to any retained packet. */
internal fun terminalRows(chunks: List<TerminalChunk>): List<TerminalRow> = buildList {
    var slices = mutableListOf<TerminalSlice>()
    var key = 0L
    // After packet eviction (or Clear), the front of the first row can be missing.
    // Its last visible substring is not proof of where the host's column zero was.
    var firstLineComplete = chunks.firstOrNull()?.index == 0L
    fun span(keyHint: Long, chunk: TerminalChunk, start: Int, end: Int) {
        if (slices.isEmpty()) key = keyHint
        slices.add(TerminalSlice(chunk.text,start,end,chunk.colors))
    }
    for (chunk in chunks) {
        val (index,text) = chunk
        if (text.isEmpty()) continue
        val newline = text.lastIndexOf('\n')
        if (newline < 0) {
            span(index * 2,chunk,0,text.length)
        } else {
            span(index * 2,chunk,0,newline)
            add(TerminalRow(key,slices,firstLineComplete))
            firstLineComplete = true
            slices = mutableListOf()
            if (newline + 1 < text.length) span(index * 2 + 1,chunk,newline + 1,text.length)
        }
    }
    if (slices.isNotEmpty()) add(TerminalRow(key,slices,firstLineComplete))
}
