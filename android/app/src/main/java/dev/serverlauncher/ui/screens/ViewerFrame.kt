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
            val pixels = ByteBuffer.wrap(rect.bgra).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
            var y = 0
            while (y < h) {
                val rows = minOf(h - y,stripe.size / w)
                pixels.get(stripe,0,w * rows)
                bitmap.setPixels(stripe,0,w,rect.x.toInt(),rect.y.toInt() + y,w,rows)
                y += rows
            }
        }
        revision++
    }

    fun clear() {
        stripe.fill(0)
        bitmap.eraseColor(Color.BLACK)
        revision = 0
    }
}
