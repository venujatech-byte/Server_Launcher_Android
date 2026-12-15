package dev.serverlauncher.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.*

/** One newly created local document. No path, cache file, broad grant or persistable permission. */
internal suspend fun Context.frameDestination(uri: Uri): AndroidDocument = withContext(Dispatchers.IO) {
    check(DocumentsContract.isDocumentUri(this@frameDestination,uri))
    check(contentResolver.getType(uri) == "image/png")
    contentResolver.describeDocument(uri).also {
        check(it.displayName.endsWith(".png",ignoreCase = true) && it.size == 0uL)
    }
}

/** Recheck both metadata and the opened descriptor. Never request truncating mode. */
internal suspend fun Context.exportFrame(
    destination: AndroidDocument, bitmap: Bitmap, visible: () -> Boolean,
) = withContext(Dispatchers.IO) {
    val job = currentCoroutineContext().job
    check(visible() && frameDestination(destination.uri) == destination)
    job.ensureActive()
    check(visible())
    val file = contentResolver.openFileDescriptor(destination.uri,"rw") ?: throw IOException()
    file.use {
        check(file.statSize == 0L)
        ParcelFileDescriptor.AutoCloseOutputStream(file).use { out ->
            writeFrame(bitmap,out,{ file.statSize }) { job.isActive && visible() }
        }
    }
}

internal const val MAX_VIEWER_PIXELS = 2_359_296
internal fun validFrameSize(width: Int, height: Int) =
    width in 1..4096 && height in 1..4096 && width * height <= MAX_VIEWER_PIXELS

internal fun writeFrame(bitmap: Bitmap, out: OutputStream, size: () -> Long, visible: () -> Boolean) {
    check(visible() && size() == 0L && validFrameSize(bitmap.width,bitmap.height))
    // No encoded image buffer. An in-progress encoder cannot be cancelled through Bitmap.compress.
    // Drop all output after revocation, even if the window is resumed before the encoder returns.
    var count = 0
    val stream = object : OutputStream() {
        private fun reserve(length: Int): Boolean {
            if (count < 0 || !visible() || length !in 0..(12 * 1024 * 1024 - count)) {
                count = -1
                return false
            }
            count += length
            return true
        }

        override fun write(value: Int) { if (reserve(1)) out.write(value) }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (reserve(length)) out.write(bytes,offset,length)
        }
    }
    check(bitmap.compress(Bitmap.CompressFormat.PNG,100,stream))
    check(count > 0 && visible() && size() == count.toLong())
}
