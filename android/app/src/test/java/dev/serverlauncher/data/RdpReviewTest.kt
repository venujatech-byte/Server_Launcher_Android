package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class RdpReviewTest {
    @Test fun acceptOnlyExactIndependentSha256() {
        val hex = "0123456789abcdef".repeat(4)
        val grouped = hex.chunked(2).joinToString(":")
        val pin = checkNotNull(rdpFingerprint(hex))
        assertEquals(32,pin.size)
        assertArrayEquals(pin,rdpFingerprint(grouped.uppercase()))
        assertEquals(grouped.uppercase(),groupedFingerprint(pin).replace('\n',':'))
        for (bad in listOf("",hex.drop(1),hex.take(40),hex+"0","0".repeat(64),
            "SHA256:" + "A".repeat(43),grouped.replace(':','-')," "+hex,hex+" ",
            hex.replace('0','０'),grouped.replaceFirst(":",""),hex.replace('c','z')))
            assertNull(rdpFingerprint(bad))
    }

    @Test fun exactDomainOrUpnWithoutAmbiguousSeparators() {
        for (ok in listOf("user","Domain\\Test Name","a.b-c_9@dept.example","a".repeat(128),
            "d".repeat(64)+"\\"+"n".repeat(128))) assertTrue(validRdpAccount(ok))
        for (bad in listOf("","domain\\","\\user","u@d@x","a\\u@b"," a","b ","u@-d","u@d.",
            "domain\\first\nlast","user\tid","a".repeat(129),"n@"+"d".repeat(65)))
            assertFalse(validRdpAccount(bad))
    }

    @Test fun secretUsesExactUtf8BytesAndNoSilentLoss() {
        val exact = "😀".repeat(128)
        assertEquals(512,rdpPasswordBytes(exact)?.size)
        assertArrayEquals("  ñ 😀 ".toByteArray(),rdpPasswordBytes("  ñ 😀 "))
        for (bad in listOf("",exact+"a","a".repeat(513),"a\u0000b","a\nb","a\rb","\uD800","\uDC00"))
            assertNull(rdpPasswordBytes(bad))
    }

    @Test fun customSizeUsesNativeBoundsAndRejectsNonAsciiAndRoundedValues() {
        for ((w,h) in listOf(640 to 480,1200 to 800,1920 to 1200)) {
            val size = checkNotNull(RdpCustomSize.parse(w.toString(),h.toString()))
            assertEquals(w,size.width.toInt())
            assertEquals(h,size.height.toInt())
            assertTrue(w*h <= MAX_VIEWER_PIXELS)
        }
        for ((w,h) in listOf("636" to "480","641" to "480","1924" to "480","640" to "479","640" to "1201",
            "06400" to "480","640" to "","６４０" to "480","640 " to "480","+640" to "480"))
            assertNull(RdpCustomSize.parse(w,h))
    }

    @Test fun displayOptionsStayWithinThePixelBudget() {
        for (display in RdpSize.entries) {
            val w = display.width.toInt()
            val h = display.height.toInt()
            assertTrue(w in 640..1280 && w % 4 == 0 && h in 480..768 && w*h <= 921_600)
        }
    }
}
