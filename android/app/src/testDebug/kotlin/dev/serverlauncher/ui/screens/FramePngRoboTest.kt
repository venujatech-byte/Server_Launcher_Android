package dev.serverlauncher.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.ByteArrayOutputStream
import dev.serverlauncher.data.writeFrame
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FramePngRoboTest {
    private val file = ByteArrayOutputStream()

    private fun image(width: Int = 4, height: Int = 2) =
        Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }

    @Test fun losslessPngUsesTheReviewedImageAndDoesNotOverwrite() {
        val bitmap = image().apply { setPixel(1,0,Color.RED) }
        fun save() = writeFrame(bitmap,file,{ file.size().toLong() }) { true }
        save()
        val original = file.toByteArray()
        assertArrayEquals(byteArrayOf(-119,80,78,71,13,10,26,10),original.copyOf(8))
        val decoded = BitmapFactory.decodeByteArray(original,0,original.size)
        assertTrue(decoded.sameAs(bitmap))
        bitmap.eraseColor(Color.BLACK)
        assertThrows(IllegalStateException::class.java) { save() }
        assertArrayEquals(original,file.toByteArray())
    }

    @Test fun revokedOrOversizedFramesCannotWrite() {
        fun save(bitmap: Bitmap, active: () -> Boolean) =
            writeFrame(bitmap,file,{ file.size().toLong() },active)
        assertThrows(IllegalStateException::class.java) { save(image()) { false } }
        assertThrows(IllegalStateException::class.java) { save(image(4097,1)) { true } }
        assertEquals(0,file.size())
        var callbacks = 0
        assertThrows(IllegalStateException::class.java) { save(image()) { ++callbacks == 1 } }
        assertTrue(callbacks > 1)
        assertEquals(0,file.size())
    }
}
