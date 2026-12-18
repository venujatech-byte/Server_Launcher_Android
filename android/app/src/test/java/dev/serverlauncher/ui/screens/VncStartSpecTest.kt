package dev.serverlauncher.ui.screens

import org.junit.Assert.*
import org.junit.Test

class VncStartSpecTest {
    @Test fun reviewedDisplayGeometryAndDepthUseNativeBounds() {
        val typical = checkNotNull(VncStartSpec.parse("1","1280","720",24))
        assertEquals(5901,typical.port)
        val edge = checkNotNull(VncStartSpec.parse("99","4096","576",32))
        assertEquals(5999,edge.port)
        assertEquals(4096,edge.width.toInt())
        assertNotNull(VncStartSpec.parse("1","320","240",16))
        assertNull(VncStartSpec.parse("0","1280","720",24))
        assertNull(VncStartSpec.parse("100","1280","720",24))
        assertNull(VncStartSpec.parse("１","1280","720",24))
        assertNull(VncStartSpec.parse("1","319","240",24))
        assertNull(VncStartSpec.parse("1","320","239",24))
        assertNull(VncStartSpec.parse("1","4096","577",24))
        assertNull(VncStartSpec.parse("1","4097","240",24))
        assertNull(VncStartSpec.parse("1","320","240",8))
    }
}
