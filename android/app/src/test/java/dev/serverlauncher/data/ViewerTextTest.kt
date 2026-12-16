package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class ViewerTextTest {
    @Test fun printableScalarsIncludingSpacesAndSurrogatePairs() {
        for (value in listOf(" ", "hello café ☕", "文🚲", "x".repeat(128), "🚲".repeat(128)))
            assertTrue(validViewerText(value))
        for (value in listOf("", "x".repeat(129), "🚲".repeat(129), "🚲".repeat(128) + "x",
            "\ud800", "a\udfff", "a\ud800z", "\udc00\ud800"))
            assertFalse(validViewerText(value))
    }

    @Test fun rejectsControlsInvisibleFormattingAndLineBreaksWithoutStripping() {
        for (ch in (0..31) + (127..159) + 0x061c + (0x200b..0x200f) + (0x2028..0x202e) +
            (0x2066..0x2069) + 0xfeff) {
            assertFalse(validViewerText("a" + ch.toChar() + "b"))
        }
    }
}
