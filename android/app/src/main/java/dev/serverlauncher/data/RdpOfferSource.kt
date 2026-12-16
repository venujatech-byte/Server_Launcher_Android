package dev.serverlauncher.data

import android.content.Context
import android.net.Uri
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The URI is used only for one bounded read. Only normalized pixels survive this method. */
internal suspend fun Context.readRdpOfferPng(uri: Uri): RdpOutgoingImage? {
    val stored = AtomicReference<ByteArray?>()
    val cancelled = AtomicBoolean()
    var mime: String? = null
    fun discard() {
        cancelled.set(true)
        stored.getAndSet(null)?.fill(0)
    }
    try {
        if (!readRdpSource(uri, readMime = true, cancel = ::discard) { stream, type, check ->
                require(type == null || type == "image/png")
                mime = type
                stored.set(stream.readPngBytes(check))
                if (cancelled.get()) discard()
            }) return null
        val bytes = stored.getAndSet(null) ?: return null
        try {
            currentCoroutineContext().ensureActive()
            return decodeRdpOutgoingPng(bytes, mime)
        }
        finally { bytes.fill(0) }
    } finally { discard() }
}

private fun InputStream.readPngBytes(checkActive: () -> Unit): ByteArray {
    var bytes = ByteArray(8192)
    try {
        var used = 0
        while (true) {
            checkActive()
            if (used == bytes.size) {
                val extra = read()
                if (extra == -1) break
                require(extra in 0..255 && used < MAX_RDP_PNG_ENCODED)
                val next = bytes.copyOf(minOf(bytes.size * 2, MAX_RDP_PNG_ENCODED))
                bytes.fill(0)
                bytes = next
                bytes[used++] = extra.toByte()
            } else {
                val room = bytes.size - used
                val size = read(bytes, used, room)
                if (size == -1) break
                require(size in 1..room)
                used += size
            }
        }
        require(used > 0)
        return bytes.copyOf(used)
    } finally { bytes.fill(0) }
}
