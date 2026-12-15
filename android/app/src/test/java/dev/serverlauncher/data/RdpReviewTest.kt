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

    @Test fun displayOptionsStayWithinThePixelBudget() {
        for (display in RdpSize.entries) {
            val w = display.width.toInt()
            val h = display.height.toInt()
            assertTrue(w in 640..1280 && w % 4 == 0 && h in 480..768 && w*h <= 921_600)
        }
    }
}
