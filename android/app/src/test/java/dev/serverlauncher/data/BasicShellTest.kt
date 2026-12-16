package dev.serverlauncher.data

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class BasicShellTest {
    @Test fun onlyVisibleSingleLinesAreReviewable() {
        assertTrue(validShellLine("printf '%s' example | wc -c"))
        assertTrue(validShellLine("é".repeat(1024)))
        listOf("", " ", "id\nexit", "id\r", "\u202eabc", "x\u0000", "\ud800", "a".repeat(1025))
            .forEach { assertFalse(validShellLine(it)) }
    }

    @Test fun brokenStreamCannotSpin() {
        val broken = object : java.io.InputStream() {
            override fun read() = error("Not used")
            override fun read(bytes: ByteArray, off: Int, len: Int) = 0
        }
        assertThrows(java.io.IOException::class.java) { basicOutput(broken) }
    }

    @Test fun combinedOutputHasABoundedRead() {
        val exact = "a".repeat(SHELL_LIMIT)
        assertEquals(exact, basicOutput(exact.byteInputStream()))
        val long = ByteArrayInputStream(ByteArray(100_000) { 65 })
        assertTrue(basicOutput(long).endsWith("[Output limited to 16 KiB]"))
        assertEquals(100_000 - SHELL_LIMIT - 1, long.available())
    }
}
