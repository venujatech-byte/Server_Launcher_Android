package dev.serverlauncher.data

import java.util.concurrent.atomic.AtomicInteger

internal data class ExecutionOutput(
    val stdout: String = "",
    val stderr: String = "",
    val exitCode: Long? = null,
    val truncated: Boolean = false,
    val issue: String? = null
) {
    val outcome: ActivityResultCode get() = when {
        exitCode == null || issue != null -> ActivityResultCode.Warning
        exitCode != 0L -> ActivityResultCode.Failed
        truncated -> ActivityResultCode.Warning
        else -> ActivityResultCode.Success
    }
}

/** A reviewed request may be consumed once, and only during the foreground review window. */
internal class ReviewGate(private val opened: Long) {
    private val state = AtomicInteger(OPEN)
    fun retire() { state.compareAndSet(OPEN, RETIRED) }
    /** A tap on Stop waiting and a late operation result must not both navigate. */
    fun finish(): Boolean = state.getAndSet(FINISHED) != FINISHED

    fun admit(now: Long, current: Boolean): Boolean =
        state.compareAndSet(OPEN, RETIRED) && current && now >= opened && now - opened < WINDOW

    companion object {
        private const val OPEN = 0
        private const val RETIRED = 1
        private const val FINISHED = 2
        const val WINDOW = 115_000L
    }
}

// Avoid laying out a single giant Text node for untrusted or newline-heavy command output.
// Keep offsets, not a second copy of the entire stream. Only visible lazy rows materialize text.
internal fun outputChunks(source: String): List<String> = object : AbstractList<String>() {
    private val boundaries = outputBoundaries(source)
    override val size get() = boundaries.size - 1
    override fun get(index: Int) = source.substring(boundaries[index], boundaries[index + 1])
}

private fun outputBoundaries(source: String): List<Int> = buildList {
    add(0)
    var begin = 0
    var lines = 0
    var lastBreak = -1
    var i = 0
    while (i < source.length) {
        val ch = source[i++]
        if (ch == '\n') {
            lines++
            lastBreak = i
        }
        if (lines >= 24 || i - begin >= 1024 && !ch.isHighSurrogate()) {
            val end = if (lastBreak > begin) lastBreak else i
            add(end)
            begin = end
            i = end
            lines = 0
            lastBreak = -1
        }
    }
    if (begin < source.length) add(source.length)
}

private fun Char.requiresEscape() = (isISOControl() && this != '\t' && this != '\n') ||
    (this > '\u007f' && category == CharCategory.FORMAT)

internal fun readableOutput(text: String): String {
    if (text.none { it.requiresEscape() }) return text
    return buildString {
        for (ch in text) {
            if (ch.requiresEscape()) append("\\u").append(ch.code.toString(16).padStart(4, '0'))
            else append(ch)
        }
    }
}
