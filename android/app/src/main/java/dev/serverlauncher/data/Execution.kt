package dev.serverlauncher.data

import java.util.concurrent.atomic.AtomicInteger
import uniffi.server_launcher_core.Session
import uniffi.server_launcher_core.SystemManagerReloadSudo
import uniffi.server_launcher_core.SystemUnitSudo

internal class SystemReloadApproval(
    val owner: Session, val workspace: String, val ticket: Long, val receipt: SystemManagerReloadSudo,
)

internal class SystemServiceApproval(
    val owner: Session, val workspace: String, val ticket: Long, val unit: String, val receipt: SystemUnitSudo,
)

internal data class ExecutionOutput(
    val stdout: String = "",
    val stderr: String = "",
    val exitCode: Long? = null,
    val truncated: Boolean = false,
    val issue: String? = null,
    val systemReloadApproval: SystemReloadApproval? = null,
    val systemServiceApproval: SystemServiceApproval? = null,
    val systemServiceQueued: Boolean = false,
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

internal fun filterOutput(text: String, query: String): String {
    val term = query.trim()
    if (term.isEmpty()) return text
    return text.lineSequence().filter { it.contains(term, ignoreCase = true) }.joinToString("\n")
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
        if (lines >= 24 || i - begin >= 1024 && !(ch.isHighSurrogate() && source.getOrNull(i)?.isLowSurrogate() == true)) {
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

internal fun readableOutput(text: String): String {
    var output: StringBuilder? = null
    var start = 0
    var i = 0
    while (i < text.length) {
        val point = text.codePointAt(i)
        val next = i + Character.charCount(point)
        if (point == 13 || !point.isReviewable(multiline = true)) {
            if (output == null) output = StringBuilder(text.length)
            output.append(text, start, i)
            for (j in i until next) output.append("\\u").append(text[j].code.toString(16).padStart(4, '0'))
            start = next
        }
        i = next
    }
    return output?.append(text, start, text.length)?.toString() ?: text
}
