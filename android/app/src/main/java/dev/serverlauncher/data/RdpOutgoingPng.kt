package dev.serverlauncher.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.PorterDuff
import android.os.Build
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One owned, top-down, tightly packed opaque sRGB B,G,R,255 payload. */
internal class RdpOutgoingBgra(
    val width: Int, val height: Int, val bytes: ByteArray,
) : AutoCloseable {
    override fun close() { bytes.fill(0) }
}

/** White-matted pixels only. UI may draw the preview but must not modify or recycle it. */
internal class RdpOutgoingImage internal constructor(bitmap: Bitmap) : AutoCloseable {
    private val owned = AtomicReference<Bitmap?>(bitmap)
    @Volatile private var retired = false
    val preview: Bitmap? get() = owned.get()

    /** Once, only after review. Stop drawing the preview before calling. */
    suspend fun takeOffer(): RdpOutgoingBgra? {
        val pendingBitmap = AtomicReference<Bitmap?>()
        val pendingOffer = AtomicReference<RdpOutgoingBgra?>()
        try {
            pendingBitmap.set(owned.getAndSet(null) ?: return null)
            withContext(Dispatchers.Default) {
                val bitmap = pendingBitmap.getAndSet(null) ?: return@withContext
                try {
                    val job = currentCoroutineContext()
                    pendingOffer.set(packOpaque(bitmap) {
                        job.ensureActive()
                        check(!retired)
                    })
                } finally {
                    bitmap.eraseOwned()
                }
            }
            currentCoroutineContext().ensureActive()
            // The caller must still recheck its route/focus and close the returned data.
            return if (retired) null else pendingOffer.getAndSet(null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            currentCoroutineContext().ensureActive()
            return null
        } catch (_: Exception) {
            return null
        } finally {
            pendingBitmap.getAndSet(null)?.eraseOwned()
            pendingOffer.getAndSet(null)?.close()
        }
    }

    override fun close() {
        retired = true
        owned.getAndSet(null)?.eraseOwned()
    }
}

/** Takes ownership immediately, including on bad input or prompt cancellation. */
internal suspend fun decodeRdpOutgoingPng(encoded: ByteArray, mime: String?): RdpOutgoingImage? {
    val pendingInput = AtomicReference<ByteArray?>(encoded)
    val pendingPreview = AtomicReference<RdpOutgoingImage?>()
    try {
        if (Build.VERSION.SDK_INT < 28) return null
        withContext(Dispatchers.Default) {
            val source = pendingInput.getAndSet(null) ?: return@withContext
            try {
                val job = currentCoroutineContext()
                val size = inspectRdpPng(source, mime) { job.ensureActive() } ?: return@withContext
                pendingPreview.set(decodeOpaque(source, size) { job.ensureActive() })
            } finally {
                source.fill(0)
            }
        }
        currentCoroutineContext().ensureActive()
        return pendingPreview.getAndSet(null)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: OutOfMemoryError) {
        currentCoroutineContext().ensureActive()
        return null
    } catch (_: Exception) {
        return null
    } finally {
        pendingInput.getAndSet(null)?.fill(0)
        pendingPreview.getAndSet(null)?.close()
    }
}

@RequiresApi(28)
private fun decodeOpaque(encoded: ByteArray, size: RdpPngSize, checkpoint: () -> Unit): RdpOutgoingImage {
    checkpoint()
    val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
    val source = ImageDecoder.createSource(ByteBuffer.wrap(encoded))
    val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        checkpoint()
        check(info.mimeType == "image/png" && !info.isAnimated)
        check(info.size.width == size.width && info.size.height == size.height)
        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
        decoder.setMutableRequired(true)
        decoder.setTargetColorSpace(srgb)
        decoder.setOnPartialImageListener { false }
    }
    var retained = false
    try {
        checkpoint()
        check(bitmap.isMutable && bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.colorSpace?.isSrgb == true)
        check(bitmap.width == size.width && bitmap.height == size.height)
        // Opaque white below the decoded pixels, in place. No extra full bitmap.
        Canvas(bitmap).drawColor(Color.WHITE, PorterDuff.Mode.DST_OVER)
        bitmap.setHasAlpha(false)
        bitmap.density = Bitmap.DENSITY_NONE
        checkpoint()
        val result = RdpOutgoingImage(bitmap)
        retained = true
        return result
    } finally {
        if (!retained) bitmap.eraseOwned()
    }
}

private fun packOpaque(bitmap: Bitmap, checkpoint: () -> Unit): RdpOutgoingBgra {
    checkpoint()
    val width = bitmap.width
    val height = bitmap.height
    check(validRdpPngSize(width, height) && !bitmap.hasAlpha())
    val stripeRows = minOf(8, height)
    val stripe = IntArray(width * stripeRows)
    val bytes = ByteArray(width * height * 4)
    var retained = false
    try {
        var cursor = 0
        for (top in 0 until height step stripeRows) {
            checkpoint()
            val rows = minOf(stripeRows, height - top)
            bitmap.getPixels(stripe, 0, width, 0, top, width, rows)
            for (i in 0 until rows * width) {
                val pixel = stripe[i]
                bytes[cursor++] = pixel.toByte()
                bytes[cursor++] = (pixel ushr 8).toByte()
                bytes[cursor++] = (pixel ushr 16).toByte()
                bytes[cursor++] = 255.toByte()
            }
        }
        checkpoint()
        val result = RdpOutgoingBgra(width, height, bytes)
        retained = true
        return result
    } finally {
        stripe.fill(0)
        if (!retained) bytes.fill(0)
    }
}

private fun Bitmap.eraseOwned() {
    if (isRecycled) return
    if (isMutable) eraseColor(Color.BLACK) else recycle()
}
