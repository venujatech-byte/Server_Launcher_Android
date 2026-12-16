package dev.serverlauncher.ui.screens

/** An LF-aligned display block. Copies text only when composed, never the whole retained stream. */
internal data class TerminalRow(val key: Long, private val slices: List<TerminalSlice>) {
    fun display(): String {
        val single = slices.singleOrNull()
        if (single != null) return single.source.substring(single.start,single.end)
        return buildString(slices.sumOf { it.end - it.start }) {
            for (slice in slices) append(slice.source,slice.start,slice.end)
        }
    }

    override fun toString() = "TerminalRow"
}

internal data class TerminalSlice(val source: String, val start: Int, val end: Int) {
    override fun toString() = "TerminalSlice"
}

/** Network packets are not lines. Adjacent blocks already draw on separate lines, so drop
 * only the LF that separates them. At most two slices refer to any retained packet. */
internal fun terminalRows(chunks: List<TerminalChunk>): List<TerminalRow> = buildList {
    var slices = mutableListOf<TerminalSlice>()
    var key = 0L
    fun span(keyHint: Long, text: String, start: Int, end: Int) {
        if (slices.isEmpty()) key = keyHint
        slices.add(TerminalSlice(text,start,end))
    }
    for ((index,text) in chunks) {
        if (text.isEmpty()) continue
        val newline = text.lastIndexOf('\n')
        if (newline < 0) {
            span(index * 2,text,0,text.length)
        } else {
            span(index * 2,text,0,newline)
            add(TerminalRow(key,slices))
            slices = mutableListOf()
            if (newline + 1 < text.length) span(index * 2 + 1,text,newline + 1,text.length)
        }
    }
    if (slices.isNotEmpty()) add(TerminalRow(key,slices))
}
