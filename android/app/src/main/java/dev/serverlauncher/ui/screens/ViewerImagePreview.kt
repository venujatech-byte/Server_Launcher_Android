package dev.serverlauncher.ui.screens

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.*
import dev.serverlauncher.R
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import uniffi.server_launcher_core.ClipboardImage
import uniffi.server_launcher_core.ClipboardImageProgress
import uniffi.server_launcher_core.DesktopViewer

internal data class ImageResponseBytes(val received: Int, val total: Int)

// Match the incoming CLIPRDR cap, excluding its 8-byte Format Data Response header.
private const val MAX_IMAGE_RESPONSE = 4_194_296u

/** Foreign callback: store one monotonic reading and post one conflated wake, never UI work. */
private class ImageProgressInbox : ClipboardImageProgress {
    // Positive values pack total in the high word and received in the low word; -1 retires.
    private val latest = AtomicLong()
    val wakes = Channel<Unit>(Channel.CONFLATED)

    override fun onBytes(received: UInt, total: UInt) {
        if (received == 0u || received >= total || total > MAX_IMAGE_RESPONSE) return
        val next = (total.toLong() shl 32) or received.toLong()
        while (true) {
            val previous = latest.get()
            if (previous < 0L || previous != 0L &&
                ((previous ushr 32) != total.toLong() || previous.toUInt() >= received)) return
            if (latest.compareAndSet(previous,next)) {
                wakes.trySend(Unit)
                return
            }
        }
    }

    fun reading(): ImageResponseBytes? {
        val sample = latest.get()
        return if (sample > 0L) ImageResponseBytes(sample.toInt(),(sample ushr 32).toInt()) else null
    }

    fun close() { latest.set(-1L); wakes.cancel() }
}

/** One explicit read from the current authenticated RDP owner. No clipboard API or files. */
internal class ViewerImagePreview(
    private val scope: CoroutineScope,
    private val peer: DesktopViewer,
    private val worker: CoroutineDispatcher = Dispatchers.Default,
    private val render: (ClipboardImage, () -> Unit) -> Bitmap? = ::previewBitmap,
    private val current: () -> Boolean,
) {
    var reviewing by mutableStateOf(false)
        private set
    var bitmap by mutableStateOf<Bitmap?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableIntStateOf(0)
        private set

    var progress by mutableStateOf<ImageResponseBytes?>(null)
        private set

    private var inbox: ImageProgressInbox? = null
    private var transfer: Job? = null
    private var expiry: Job? = null
    private var closed = false

    private fun available() = !closed && scope.isActive && current() &&
        try { peer.imagePreviewAvailable() } catch (_: IllegalStateException) { false }

    fun openReview() {
        if (closed || busy || reviewing || bitmap != null) return
        reviewing = available()
        message = if (reviewing) 0 else R.string.rdp_image_unavailable
    }

    fun request() {
        if (!reviewing || closed || busy) return
        reviewing = false
        if (!available()) { message = R.string.rdp_image_unavailable; return }
        busy = true
        message = R.string.rdp_image_receiving
        val request = ImageProgressInbox()
        inbox = request
        transfer = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Non-immediate Main dispatch keeps even an in-process callback nonblocking.
            val observe = launch(Dispatchers.Main) {
                for (wake in request.wakes) {
                    if (inbox !== request || !available()) {
                        clearProgress(request)
                        break
                    }
                    progress = request.reading()
                }
            }
            // Returning a Bitmap directly from withContext could lose it
            // on prompt cancellation before the Main continuation resumes.
            val unadopted = AtomicReference<Bitmap?>()
            try {
                val result = try { peer.receiveClipboardImage(request) }
                finally { clearProgress(request); observe.cancel() }
                try {
                    if (!isActive || !available()) return@launch
                    if (result != null) {
                        message = R.string.rdp_image_preparing
                        withContext(worker) { unadopted.set(render(result) { ensureActive() }) }
                    }
                    if (!isActive || !available()) return@launch
                    val decoded = unadopted.get()
                    if (decoded == null) {
                        message = R.string.rdp_image_empty
                        return@launch
                    }
                    bitmap = decoded
                    unadopted.set(null) // Same main turn, after exact foreground ownership was checked.
                    message = 0
                    expiry = scope.launch {
                        delay(30_000L)
                        if (bitmap === decoded) {
                            discard()
                            message = R.string.rdp_image_expired
                        }
                    }
                } finally { result?.bgra?.fill(0) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (!closed) message = R.string.rdp_image_failed }
            finally {
                unadopted.getAndSet(null)?.eraseColor(Color.BLACK)
                busy = false
            }
        }
    }

    private fun clearProgress(request: ImageProgressInbox? = inbox) {
        request?.close()
        if (inbox === request) { inbox = null; progress = null }
    }

    fun discard() {
        clearProgress()
        transfer?.cancel()
        expiry?.cancel()
        expiry = null
        bitmap?.eraseColor(Color.BLACK)
        bitmap = null
        reviewing = false
        message = 0
    }

    fun close() {
        if (closed) return
        closed = true
        discard()
    }
}

internal fun previewBitmap(item: ClipboardImage, check: () -> Unit): Bitmap? {
    val width = item.width.toInt()
    val height = item.height.toInt()
    if (width !in 1..2048 || height !in 1..2048 || width * height > 1_000_000 ||
        item.bgra.size != width * height * 4) return null
    var stripe: IntArray? = null
    var bitmap: Bitmap? = null
    var finished = false
    return try {
        check()
        val rowBuffer = IntArray(minOf(width * height,65_536))
        stripe = rowBuffer
        val image = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        bitmap = image
        paintViewerBgra(image,item.bgra,0,0,width,height,rowBuffer,check)
        finished = true
        image
    } catch (_: OutOfMemoryError) { null }
    finally {
        stripe?.fill(0)
        if (!finished) bitmap?.eraseColor(Color.BLACK)
    }
}
