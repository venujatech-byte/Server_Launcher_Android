package dev.serverlauncher.ui.screens

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import dev.serverlauncher.data.MAX_VIEWER_PIXELS
import dev.serverlauncher.data.validFrameSize
import java.nio.ByteBuffer
import java.nio.ByteOrder
import uniffi.server_launcher_core.DesktopRect

/** One mutable display. Only the UI thread changes it; the draw phase observes revision. */
internal class ViewerFrame(val width: Int, val height: Int) {
    init {
        require(validFrameSize(width,height))
    }
    private val bitmap = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
    val image = bitmap.asImageBitmap()
    private val stripe = IntArray(minOf(65_536,width * height))
    var revision by mutableIntStateOf(0)
        private set

    fun paint(rects: List<DesktopRect>) {
        require(rects.size in 1..1024)
        var remaining = MAX_VIEWER_PIXELS
        // Reject an invalid frame before touching any visible pixels.
        for (rect in rects) {
            val w = rect.width.toInt()
            val h = rect.height.toInt()
            require(w in 1..width - rect.x.toInt() && h in 1..height - rect.y.toInt())
            require(w * h <= remaining && rect.bgra.size == w * h * 4)
            remaining -= w * h
        }
        for (rect in rects) {
            val w = rect.width.toInt()
            val h = rect.height.toInt()
            paintViewerBgra(bitmap,rect.bgra,rect.x.toInt(),rect.y.toInt(),w,h,stripe)
        }
        revision++
    }

    fun clear() {
        stripe.fill(0)
        bitmap.eraseColor(Color.BLACK)
        revision = 0
    }
}

// Ownership and dimensions are checked by each caller. A stripe avoids a second full pixel buffer.
internal inline fun paintViewerBgra(
    bitmap: Bitmap, bytes: ByteArray, x: Int, y: Int, width: Int, height: Int, stripe: IntArray,
    check: () -> Unit = {},
) {
    val pixels = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
    var row = 0
    while (row < height) {
        check()
        val rows = minOf(height - row,stripe.size / width)
        pixels.get(stripe,0,width * rows)
        bitmap.setPixels(stripe,0,width,x,y + row,width,rows)
        row += rows
    }
}
