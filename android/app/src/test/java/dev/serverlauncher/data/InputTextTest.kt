package dev.serverlauncher.data

import org.junit.Assert.assertEquals
import org.junit.Test

class InputTextTest {
    @Test fun handlesUtf8WidthsAndOnlyExplicitMultilineControls() {
        for (item in listOf("", "ascii", "mañana", "සිංහල", "日", "𐐀", "🙂", "\u07ff\u0800", "a\tb\r\n")) {
            assertEquals(item.toByteArray().size, item.reviewedUtf8Size(multiline = true))
            if (item.none(Char::isISOControl)) assertEquals(item.toByteArray().size, item.reviewedUtf8Size())
        }
        for (item in listOf("\t", "\r", "\n")) assertEquals(-1, item.reviewedUtf8Size())
    }

    @Test fun rejectsMalformedSupplementaryAndInvisibleFormatting() {
        for (item in listOf("\u0000", "\u0085", "\u2028", "\u2029", "\u202e", "\ud800",
            "\udc00", "\udb40\udc01", "\udb40\udc20", "ok\ud800x", "ok\udc01x")) {
            assertEquals(-1, item.reviewedUtf8Size(multiline = true))
        }
    }
}
