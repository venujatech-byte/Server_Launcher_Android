package dev.serverlauncher.ui.screens

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.DesktopPoint
import uniffi.server_launcher_core.DesktopRect

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class VncCopyRectRoboTest {
    private class Move(val sx: Int, val sy: Int, val x: Int, val y: Int, val w: Int, val h: Int) {
        fun event() = DesktopRect(x.toUShort(),y.toUShort(),w.toUShort(),h.toUShort(),
            byteArrayOf(),copyFrom = DesktopPoint(sx.toUShort(),sy.toUShort()))
    }

    private fun raw(x: Int, y: Int, w: Int, h: Int, color: (Int,Int) -> Int): DesktopRect {
        val bgra = ByteArray(w * h * 4)
        var i = 0
        for (dy in 0 until h) for (dx in 0 until w) {
            val argb = color(dx,dy)
            bgra[i++] = argb.toByte()
            bgra[i++] = (argb ushr 8).toByte()
            bgra[i++] = (argb ushr 16).toByte()
            bgra[i++] = -1
        }
        return DesktopRect(x.toUShort(),y.toUShort(),w.toUShort(),h.toUShort(),bgra)
    }

    private fun Bitmap.read(out: IntArray) { getPixels(out,0,width,0,0,width,height) }

    @Test fun scrollingAndHorizontalOverlapMatchCanonicalRawWithoutReplacingBitmap() {
        val w = 1280
        val h = 720
        val copy = ViewerFrame(w,h,copyAllowed = true)
        val rawOnly = ViewerFrame(w,h)
        val bitmap = copy.image.asAndroidBitmap()
        val canonical = rawOnly.image.asAndroidBitmap()
        val initial = IntArray(w * h) { i ->
            // Different color per pixel/row, fully opaque, no accidental identical stripes.
            (i * 1_227_713) or 0xff000000.toInt()
        }
        val seed = raw(0,0,w,h) { x,y -> initial[y * w + x] }
        val expected = IntArray(w * h)
        val actual = IntArray(w * h)
        val expectedRaw = IntArray(w * h)
        for (move in listOf(
            Move(12,8,54,65,1200,640), Move(54,65,12,8,1200,640),
            Move(20,35,60,35,1200,640), Move(60,35,20,35,1200,640)
        )) {
            copy.clear()
            rawOnly.clear()
            copy.paint(listOf(seed))
            rawOnly.paint(listOf(seed))
            val update = raw(move.x,move.y,move.w,move.h) { x,y ->
                initial[(move.sy + y) * w + move.sx + x]
            }
            val event = move.event()
            assertEquals(3_072_000,update.bgra.size)
            assertTrue(event.bgra.isEmpty())
            copy.paint(listOf(event))
            rawOnly.paint(listOf(update))
            initial.copyInto(expected)
            for (row in 0 until move.h) {
                val from = (move.sy + row) * w + move.sx
                initial.copyInto(expected,(move.y + row) * w + move.x,from,from + move.w)
            }
            bitmap.read(actual)
            canonical.read(expectedRaw)
            assertSame(bitmap,copy.image.asAndroidBitmap())
            assertArrayEquals(expected,expectedRaw)
            assertArrayEquals(expected,actual)
            assertEquals(2,copy.revision)
        }
        // Copy rectangles still count toward the cumulative painted-pixel budget.
        val whole = Move(0,0,0,0,w,h).event()
        assertThrows(IllegalArgumentException::class.java) { copy.paint(listOf(whole,whole,whole)) }
        assertEquals(2,copy.revision)
        bitmap.read(actual)
        assertArrayEquals(expected,actual)
    }

    @Test fun copyRequiresAnEarlierFullRawPaintOnThisVncSurface() {
        val copy = Move(1,1,2,2,1,1).event()
        val seed = raw(0,0,8,8) { _,_ -> Color.RED }
        val frame = ViewerFrame(8,8,copyAllowed = true)
        val bitmap = frame.image.asAndroidBitmap()
        assertThrows(IllegalArgumentException::class.java) { frame.paint(listOf(seed,copy)) }
        assertEquals(Color.BLACK,bitmap.getPixel(0,0))
        assertEquals(0,frame.revision)
        frame.paint(listOf(raw(0,0,4,8) { _,_ -> Color.BLUE }, raw(4,0,4,8) { _,_ -> Color.RED }))
        assertThrows(IllegalArgumentException::class.java) { frame.paint(listOf(copy)) }
        assertEquals(1,frame.revision)
        frame.paint(listOf(seed,raw(1,1,1,1) { _,_ -> Color.GREEN }))
        assertThrows(IllegalArgumentException::class.java) { frame.paint(listOf(copy)) }
        assertEquals(Color.GREEN,bitmap.getPixel(1,1))
        assertEquals(2,frame.revision)
        frame.paint(listOf(seed))
        frame.paint(listOf(copy))
        assertEquals(Color.RED,bitmap.getPixel(2,2))
        frame.clear()
        assertSame(bitmap,frame.image.asAndroidBitmap())
        assertEquals(Color.BLACK,bitmap.getPixel(2,2))
        assertEquals(0,frame.revision)
        assertThrows(IllegalArgumentException::class.java) { frame.paint(listOf(copy)) }

        val nonVnc = ViewerFrame(8,8)
        nonVnc.paint(listOf(seed))
        assertThrows(IllegalArgumentException::class.java) { nonVnc.paint(listOf(copy)) }
        assertEquals(1,nonVnc.revision)
        assertEquals(Color.RED,nonVnc.image.asAndroidBitmap().getPixel(2,2))
    }

    @Test fun selfCopiesValidateButDoNotInvalidateTheSeededBitmap() {
        val frame = ViewerFrame(4,4,copyAllowed = true)
        val bitmap = frame.image.asAndroidBitmap()
        val self = Move(1,1,1,1,2,2).event()
        val whole = Move(0,0,0,0,4,4).event()
        val seed = raw(0,0,4,4) { x,y -> if (x == 1 && y == 1) Color.RED else Color.BLUE }
        assertThrows(IllegalArgumentException::class.java) { frame.paint(listOf(self)) }
        assertEquals(0,frame.revision)
        assertEquals(Color.BLACK,bitmap.getPixel(1,1))
        frame.paint(listOf(seed))
        val before = IntArray(16).also { bitmap.read(it) }
        assertEquals(Color.RED,before[5])
        frame.paint(listOf(self,whole))
        for (invalid in listOf(Move(3,3,3,3,2,2).event(),self.copy(bgra = byteArrayOf(1)))) {
            assertThrows(IllegalArgumentException::class.java) { frame.paint(listOf(self,invalid)) }
        }
        assertEquals(1,frame.revision)
        assertSame(bitmap,frame.image.asAndroidBitmap())
        assertArrayEquals(before,IntArray(16).also { bitmap.read(it) })

        val nonVnc = ViewerFrame(4,4)
        nonVnc.paint(listOf(seed))
        assertThrows(IllegalArgumentException::class.java) { nonVnc.paint(listOf(self)) }
        assertEquals(1,nonVnc.revision)
    }

    @Test fun mixedUpdatesFollowWireOrderAndMalformedCopyNeverPartlyPaints() {
        val frame = ViewerFrame(8,8,copyAllowed = true)
        val bitmap = frame.image.asAndroidBitmap()
        frame.paint(listOf(raw(0,0,8,8) { _,_ -> Color.BLUE }))
        val red = raw(1,1,1,1) { _,_ -> Color.RED }
        val green = raw(1,1,1,1) { _,_ -> Color.GREEN }
        val copy = Move(1,1,3,3,1,1).event()
        for (invalid in listOf(copy.copy(copyFrom = DesktopPoint(8u,0u)),
            copy.copy(copyFrom = DesktopPoint(0u,65535u)), copy.copy(x = 8u),
            copy.copy(y = 65535u), copy.copy(width = 0u), copy.copy(height = 0u),
            copy.copy(copyFrom = DesktopPoint(7u,7u),width = 2u), copy.copy(bgra = byteArrayOf(0)),
            copy.copy(copyFrom = null))) {
            assertThrows(IllegalArgumentException::class.java) { frame.paint(listOf(red,invalid)) }
            assertEquals(Color.BLUE,bitmap.getPixel(1,1))
            assertEquals(Color.BLUE,bitmap.getPixel(3,3))
            assertEquals(1,frame.revision)
        }
        val self = Move(1,1,1,1,1,1).event()
        frame.paint(listOf(self,red,copy,self,green))
        assertEquals(Color.RED,bitmap.getPixel(3,3))
        assertEquals(Color.GREEN,bitmap.getPixel(1,1))
        assertEquals(2,frame.revision)
    }
}
