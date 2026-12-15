package dev.serverlauncher.ui.screens

import android.graphics.Color
import dev.serverlauncher.data.ViewerProtocol
import androidx.compose.ui.graphics.asAndroidBitmap
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.server_launcher_core.DesktopRect

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class VncFrameRoboTest {
    @Test fun exactAccountAndServiceRangeOnly() {
        val saved = "host.test"
        assertEquals(5900u.toUShort(),privatePort(ViewerProtocol.VNC,saved,saved,"5900"))
        assertEquals(5999u.toUShort(),privatePort(ViewerProtocol.VNC,saved,"127.0.0.1","5999"))
        for (port in listOf("22","5899","6000","05901","5901 ","+5901","5e03"))
            assertNull(privatePort(ViewerProtocol.VNC,saved,saved,port))
        for (target in listOf("other.test","host.test:5900","127.0.0.2","::1","localhost","user@host.test"))
            assertNull(privatePort(ViewerProtocol.VNC,saved,target,"5900"))
        assertNull(privatePort(ViewerProtocol.VNC,"invalid/test","127.0.0.1","5901"))
        assertEquals(3389u.toUShort(),privatePort(ViewerProtocol.RDP,saved,saved,"3389"))
        assertEquals(3389u.toUShort(),privatePort(ViewerProtocol.RDP,saved,"127.0.0.1","3389"))
        for (port in listOf("22","5900","3388","3390","03389"))
            assertNull(privatePort(ViewerProtocol.RDP,saved,saved,port))
        assertNull(privatePort(ViewerProtocol.RDP,saved,"other.test","3389"))
        assertTrue(vncPasswordAllowed(" 123456~"))
        for (value in listOf("","123456789","first\n","noné","\u0000")) assertFalse(vncPasswordAllowed(value))
    }

    @Test fun rejectOffScreenPositionsAndPreserveLastPixel() {
        assertEquals(0u.toUShort(),viewerAxis(0f,100,640))
        assertEquals(320u.toUShort(),viewerAxis(50f,100,640))
        assertEquals(639u.toUShort(),viewerAxis(99.99f,100,640))
        for (invalid in listOf(-1f,Float.NaN,Float.POSITIVE_INFINITY,100f))
            assertNull(viewerAxis(invalid,100,640))
        assertNull(viewerAxis(0f,0,640))
        assertNull(viewerAxis(0f,100,0))
    }

    @Test fun updateCrossesStripeBoundaryAndReusesTheSameBitmap() {
        val frame = ViewerFrame(257,257)
        val image = frame.image.asAndroidBitmap()
        val bgra = byteArrayOf(0xaa.toByte(),0x22,0x33,-1)
        val pixels = ByteArray(257 * 257 * 4) { bgra[it and 3] }
        frame.paint(listOf(DesktopRect(0u,0u,257u,257u,pixels)))
        assertEquals(0xff3322aa.toInt(),image.getPixel(0,0))
        assertEquals(0xff3322aa.toInt(),image.getPixel(256,256))
        frame.paint(listOf(DesktopRect(55u,19u,1u,1u,byteArrayOf(0,0,-1,-1))))
        assertSame(image,frame.image.asAndroidBitmap())
        assertEquals(Color.RED,image.getPixel(55,19))
        assertEquals(0xff3322aa.toInt(),image.getPixel(56,19))
        assertEquals(2,frame.revision)
        frame.clear()
        assertEquals(Color.BLACK,image.getPixel(55,19))
        assertEquals(0,frame.revision)
    }

    @Test fun invalidUpdateNeverPartiallyPaints() {
        assertThrows(IllegalArgumentException::class.java) { ViewerFrame(4097,1) }
        assertThrows(IllegalArgumentException::class.java) { ViewerFrame(2048,1153) }
        val frame = ViewerFrame(512,512)
        val tile = DesktopRect(0u,0u,1u,1u,byteArrayOf(0,0,-1,-1))
        for (bad in listOf(tile.copy(x = 512u),tile.copy(y = 512u),tile.copy(width = 0u),
            tile.copy(height = 0u),tile.copy(bgra = byteArrayOf(1)),
            tile.copy(width = 65535u,height = 65535u))) {
            assertThrows(IllegalArgumentException::class.java) { frame.paint(listOf(tile,bad)) }
        }
        assertThrows(IllegalArgumentException::class.java) { frame.paint(List(1025) { tile }) }
        val full = DesktopRect(0u,0u,512u,512u,ByteArray(512*512*4))
        assertThrows(IllegalArgumentException::class.java) { frame.paint(List(10) { full }) }
        assertEquals(Color.BLACK,frame.image.asAndroidBitmap().getPixel(0,0))
        assertEquals(0,frame.revision)
    }
}
