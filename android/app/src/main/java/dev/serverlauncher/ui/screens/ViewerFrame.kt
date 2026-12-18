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
import uniffi.server_launcher_core.DesktopPoint
import uniffi.server_launcher_core.DesktopRect

/** One mutable display. Only the UI thread changes it; the draw phase observes revision. */
internal class ViewerFrame(val width: Int, val height: Int, private val copyAllowed: Boolean = false) {
    init {
        require(validFrameSize(width,height))
    }
    private val bitmap = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
    val image = bitmap.asImageBitmap()
    private val stripe = IntArray(minOf(65_536,width * height))
    private var seeded = false
    var revision by mutableIntStateOf(0)
        private set

    fun paint(rects: List<DesktopRect>) {
        require(rects.size in 1..1024)
        var remaining = MAX_VIEWER_PIXELS
        var fullRaw = false
        // Reject an invalid frame before touching visible pixels. A copy needs
        // the complete surface from an earlier, already-painted update.
        for (rect in rects) {
            val x = rect.x.toInt()
            val y = rect.y.toInt()
            val w = rect.width.toInt()
            val h = rect.height.toInt()
            require(w in 1..width - x && h in 1..height - y)
            val pixels = w * h
            require(pixels <= remaining)
            remaining -= pixels
            val source = rect.copyFrom
            if (source == null) {
                require(rect.bgra.size == pixels * 4)
                if (copyAllowed && rects.size == 1 && x == 0 && y == 0 && w == width && h == height) fullRaw = true
            } else {
                require(copyAllowed && seeded && rect.bgra.isEmpty() &&
                    w <= width - source.x.toInt() && h <= height - source.y.toInt())
            }
        }
        var wrotePixels = false
        for (rect in rects) {
            val x = rect.x.toInt()
            val y = rect.y.toInt()
            val w = rect.width.toInt()
            val h = rect.height.toInt()
            val source = rect.copyFrom
            if (source == null) {
                paintViewerBgra(bitmap,rect.bgra,x,y,w,h,stripe)
                wrotePixels = true
            } else if (copyRect(source,x,y,w,h)) {
                wrotePixels = true
            }
        }
        if (fullRaw) seeded = true
        if (wrotePixels) revision++
    }

    private fun copyRect(source: DesktopPoint, x: Int, y: Int, w: Int, h: Int): Boolean {
        val sx = source.x.toInt()
        val sy = source.y.toInt()
        if (sx == x && sy == y) return false
        // Read the whole stripe before writing. When moving down, walk from
        // the bottom so a destination never overwrites the next source stripe.
        val rowsPerStripe = stripe.size / w
        var left = h
        while (left > 0) {
            val rows = minOf(left,rowsPerStripe)
            val row = if (y > sy) left - rows else h - left
            bitmap.getPixels(stripe,0,w,sx,sy + row,w,rows)
            bitmap.setPixels(stripe,0,w,x,y + row,w,rows)
            left -= rows
        }
        return true
    }

    fun clear() {
        seeded = false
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
