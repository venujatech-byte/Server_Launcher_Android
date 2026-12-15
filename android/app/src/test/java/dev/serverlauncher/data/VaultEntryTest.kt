package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class VaultEntryTest {
    private val key = "0123456789ABCDEFBA9876543210FEDC"

    @Test fun checkFormatWithoutAcceptingMissingDigitsOrUnicodeLookalikes() {
        assertTrue(recoveryKeyShape(key))
        assertTrue(recoveryKeyShape(key.lowercase().chunked(4).joinToString("- ")))
        listOf(key.dropLast(1), key + "0", key.replace('B', 'G'), key.replace('0', '０'),
            key + "\n", " ".repeat(33) + key).forEach { assertFalse(recoveryKeyShape(it)) }
    }

    @Test fun displayGroupsInOrderAndClearsGlyphsEvenIfDrawingFails() {
        var buffer: CharArray? = null
        val rows = mutableListOf<String>()
        renderRecoveryRows(key.encodeToByteArray()) { index, row ->
            assertEquals(rows.size, index)
            rows.add(row.concatToString())
            buffer = row
        }
        assertEquals(listOf("0123 4567 89AB CDEF", "BA98 7654 3210 FEDC"), rows)
        assertTrue(checkNotNull(buffer).all { it == '\u0000' })
        assertThrows(IllegalStateException::class.java) {
            renderRecoveryRows(key.encodeToByteArray()) { _, row ->
                buffer = row
                error("interrupted")
            }
        }
        assertTrue(checkNotNull(buffer).all { it == '\u0000' })
        assertThrows(IllegalArgumentException::class.java) {
            renderRecoveryRows(byteArrayOf(1)) { _, _ -> fail("invalid input reached renderer") }
        }
    }
}
