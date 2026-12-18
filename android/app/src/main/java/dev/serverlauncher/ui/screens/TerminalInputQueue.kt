package dev.serverlauncher.ui.screens

import dev.serverlauncher.data.reviewedUtf8Size
import uniffi.server_launcher_core.TerminalKey

internal sealed interface TerminalWrite {
    class Text(val bytes: ByteArray) : TerminalWrite
    class Key(val key: TerminalKey) : TerminalWrite
    class Modified(val letter: UByte, val ctrl: Boolean, val alt: Boolean) : TerminalWrite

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
    private var rejected = false
    val unresolved get() = composition != null || rejected

    fun compose(value: CharSequence): Boolean {
        if (!active()) { clear(); return false }
        discardComposition()
        if (value.isEmpty()) return true
        val text = safe(value) ?: return reject()
        rejected = false
        composition = text.toCharArray()
        return true
    }

    fun commit(value: CharSequence): Boolean {
        if (!active()) { clear(); return false }
        // An IME may offer a newline as text. It is never permission to submit;
        // leave the existing composition intact for a separate explicit Enter.
        if (value.length == 1 && value[0] == '\n') return false
        discardComposition()
        if (value.isEmpty()) return true
        val text = safe(value) ?: return reject()
        rejected = !send(text)
        return !rejected
    }

    fun finish(): Boolean {
        if (!active()) { clear(); return false }
        if (rejected) return false
        val pending = composition ?: return true
        composition = null
        return try { send(String(pending)) || reject() } finally { pending.fill('\u0000') }
    }

    private fun reject(): Boolean {
        rejected = true
        return false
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
        discardComposition()
        rejected = false
    }

    private fun discardComposition() {
        composition?.fill('\u0000')
        composition = null
    }

    private fun safe(value: CharSequence): String? =
        if (value.length > 1024) null else value.toString().takeIf { it.reviewedUtf8Size() in 1..1024 }
}
