package dev.serverlauncher.ui.screens

import android.content.ClipData
import android.os.SystemClock
import androidx.compose.runtime.*
import dev.serverlauncher.R
import dev.serverlauncher.data.phoneText
import dev.serverlauncher.data.remoteText
import kotlinx.coroutines.*
import uniffi.server_launcher_core.DesktopViewer

/** One explicit, foreground-only offer or request. No ClipboardManager listener or retained history. */
internal class ViewerClipboard(
    private val scope: CoroutineScope,
    private val peer: DesktopViewer,
    val latin1: Boolean,
    private val current: () -> Boolean,
) {
    class Preview(val bytes: ByteArray, val remote: Boolean) {
        val expires = SystemClock.elapsedRealtime() + 30_000L
    }

    var showing by mutableStateOf(false)
        private set
    var preview by mutableStateOf<Preview?>(null)
        private set
    var pasteReceipt by mutableStateOf<ViewerPasteReceipt?>(null)
        private set
    var message by mutableIntStateOf(0)
        private set
    var busy by mutableStateOf(false)
        private set

    private var timer: Job? = null
    private var transfer: Job? = null
    private var sending: ByteArray? = null
    private var closed = false

    private fun available() = !closed && scope.isActive && current() &&
        try { peer.clipboardAvailable() } catch (_: IllegalStateException) { false }

    fun open() {
        if (busy || showing || closed) return
        if (pasteReceipt != null) {
            pasteReceipt = null
            timer?.cancel()
        }
        showing = available()
        message = if (showing) 0 else R.string.clip_unavailable
    }

    private fun canRead(): Boolean {
        if (!showing || preview != null || busy) return false
        if (available()) return true
        showing = false
        message = R.string.clip_unavailable
        return false
    }

    fun read(readPhone: () -> ClipData?) {
        if (!canRead()) return
        val bytes = try { phoneText(readPhone(),latin1) } catch (_: RuntimeException) { null }
        review(bytes,false)
    }

    fun request() {
        if (!canRead()) return
        showing = false
        // Return to the display while waiting: the user may need to click Copy remotely.
        exchange(if (latin1) R.string.clip_waiting else R.string.clip_rdp_wait) {
            review(peer.receiveClipboardText(),true)
        }
    }

    private fun review(bytes: ByteArray?, remote: Boolean) {
        if (!available() || bytes == null || remoteText(bytes,latin1) == null) {
            bytes?.fill(0)
            if (!closed) message = when {
                !remote -> R.string.clip_invalid
                latin1 -> R.string.clip_empty
                else -> R.string.clip_rdp_empty
            }
            return
        }
        val item = Preview(bytes,remote)
        preview = item
        showing = true
        message = 0
        timer = scope.launch {
            delay(30_000L)
            if (preview === item) { discard(); message = R.string.clip_expired }
        }
    }

    fun confirm(item: Preview, copyToPhone: (String) -> Boolean) {
        if (!showing || busy || item !== preview) return
        preview = null
        timer?.cancel()
        showing = false
        if (SystemClock.elapsedRealtime() >= item.expires || !available()) {
            item.bytes.fill(0)
            message = R.string.clip_expired
            return
        }
        if (item.remote) {
            try {
                val text = remoteText(item.bytes,latin1)
                message = if (text != null && copyToPhone(text)) R.string.clip_copied else R.string.clip_failed
            } finally { item.bytes.fill(0) }
        } else {
            sending = item.bytes
            val receipt = ViewerPasteReceipt(SystemClock.elapsedRealtime())
            exchange(if (latin1) R.string.clip_sending else R.string.clip_rdp_offering) {
                try {
                    val offered = peer.sendClipboardText(item.bytes)
                    if (!closed) {
                        val accepted = offered && available()
                        message = when {
                            !accepted -> if (latin1) R.string.clip_failed else R.string.clip_rdp_refused
                            latin1 -> R.string.clip_sent
                            else -> R.string.clip_rdp_offered
                        }
                        if (accepted && receipt.fresh(SystemClock.elapsedRealtime())) {
                            pasteReceipt = receipt
                            timer = scope.launch {
                                delay(receipt.remaining(SystemClock.elapsedRealtime()))
                                if (pasteReceipt === receipt) pasteReceipt = null
                            }
                        }
                    }
                } finally { item.bytes.fill(0); sending = null }
            }
        }
    }

    private fun exchange(status: Int, event: suspend () -> Unit) {
        busy = true
        message = status
        transfer = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { event() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (!closed) message = R.string.clip_failed }
            finally { busy = false }
        }
    }

    fun canPaste(receipt: ViewerPasteReceipt) = pasteReceipt === receipt && !showing && !busy &&
        receipt.fresh(SystemClock.elapsedRealtime()) && available()

    fun claimPaste(receipt: ViewerPasteReceipt): Boolean {
        if (!canPaste(receipt)) return false
        pasteReceipt = null
        timer?.cancel()
        return true
    }

    fun discard() {
        timer?.cancel()
        pasteReceipt = null
        preview?.bytes?.fill(0)
        preview = null
        showing = false
        message = 0
    }

    fun close() {
        if (closed) return
        closed = true
        sending?.fill(0)
        sending = null
        discard()
        transfer?.cancel()
    }
}
