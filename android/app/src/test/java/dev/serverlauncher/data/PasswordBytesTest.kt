package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class PasswordBytesTest {
    @Test fun sshPreservesSpacesNonAsciiAndComposition() {
        for (input in listOf(" ", "  ñ e\u0301 😀 ", "é", "x".repeat(4096), "😀".repeat(1024))) {
            assertArrayEquals(input.toByteArray(), sshPasswordBytes(StringBuilder(input)))
        }
    }

    @Test fun sshRejectsEmptyControlsMalformedAndOversizedInputWithoutTruncation() {
        for (bad in listOf("", "a\u0000", "a\r", "a\n", "a\t", "b\u007f", "c\u009f",
                "x\uD800", "\uDC00y", "😀".repeat(1024) + " ", "x".repeat(4097))) {
            assertNull(sshPasswordBytes(bad))
        }
    }
}
