package dev.serverlauncher.ui.screens

import dev.serverlauncher.data.reviewedUtf8Size
import uniffi.server_launcher_core.TerminalKey

internal sealed interface TerminalWrite {
    class Text(val bytes: ByteArray) : TerminalWrite
    class Key(val key: TerminalKey) : TerminalWrite

    fun discard() {
        if (this is Text) bytes.fill(0)
    }
}

/** Ordered, foreground-only input. Changes to its lifetime and draining occur on the UI thread. */
internal class TerminalInputQueue {
    private val writes = ArrayDeque<TerminalWrite>()
    private var bytes = 0
    val isNotEmpty get() = writes.isNotEmpty()

    fun offer(write: TerminalWrite): Boolean {
        val size = (write as? TerminalWrite.Text)?.bytes?.size ?: 0
        if (writes.size == 64 || size > 8192 - bytes) {
            write.discard()
            return false
        }
        writes.addLast(write)
        bytes += size
        return true
    }

    fun take(): TerminalWrite? = writes.removeFirstOrNull()?.also {
        if (it is TerminalWrite.Text) bytes -= it.bytes.size
    }

    fun clear() {
        for (write in writes) write.discard()
        writes.clear()
        bytes = 0
    }
}

/** No editor history. Keep only an uncommitted IME composition owned by this input connection. */
internal class TerminalImeText(
    private val active: () -> Boolean, private val send: (String) -> Boolean,
) {
    private var composition: CharArray? = null

    fun compose(value: CharSequence): Boolean {
        clear()
        if (!active()) return false
        if (value.isEmpty()) return true
        val text = safe(value) ?: return false
        composition = text.toCharArray()
        return true
    }

    fun commit(value: CharSequence): Boolean {
        clear()
        if (!active()) return false
        if (value.isEmpty()) return true
        return safe(value)?.let(send) == true
    }

    fun finish(): Boolean {
        val pending = composition ?: return active()
        composition = null
        return try { active() && send(String(pending)) } finally { pending.fill('\u0000') }
    }

    fun eraseComposition(): Boolean {
        val pending = composition ?: return false
        if (!active()) { clear(); return false }
        val len = pending.size
        val remove = if (len > 1 && pending[len - 1].isLowSurrogate() && pending[len - 2].isHighSurrogate()) 2 else 1
        composition = if (len == remove) null else pending.copyOf(len - remove)
        pending.fill('\u0000')
        return true
    }

    fun clear() {
        composition?.fill('\u0000')
        composition = null
    }

    private fun safe(value: CharSequence): String? =
        if (value.length > 1024) null else value.toString().takeIf { it.reviewedUtf8Size() in 1..1024 }
}
