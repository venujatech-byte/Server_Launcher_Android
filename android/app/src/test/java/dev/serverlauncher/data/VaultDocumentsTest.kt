package dev.serverlauncher.data

import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VaultDocumentsTest {
    @Test fun boundedReadRejectsEmptyOversizedOrStalledProviders() {
        assertArrayEquals(byteArrayOf(1, 2, 3), boundedArchive(byteArrayOf(1, 2, 3).inputStream(), 3))
        assertThrows(IOException::class.java) { boundedArchive(ByteArray(0).inputStream()) }
        val overflow = ByteArray(100).inputStream()
        assertThrows(IOException::class.java) { boundedArchive(overflow, 3) }
        assertEquals(96, overflow.available())
        val stalled = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = 0
        }
        assertThrows(IOException::class.java) { boundedArchive(stalled) }
    }

    @Test fun passwordBytesAreRetiredOnEveryExit() {
        var observed: ByteArray? = null
        val sample = "temporary 🔐 phrase"
        runBlocking {
            withVaultPassword(StringBuilder(sample)) { value ->
                assertArrayEquals(sample.encodeToByteArray(), value)
                observed = value
            }
        }
        assertTrue(observed!!.all { it == 0.toByte() })
        assertThrows(CancellationException::class.java) { runBlocking {
            withVaultPassword(sample) { value ->
                observed = value
                throw CancellationException("fixture")
            }
        } }
        assertTrue(observed!!.all { it == 0.toByte() })
    }

    @Test fun passwordBoundsUseCodePointsAndUtf8Bytes() {
        for (input in listOf("             ", "short", "🔐".repeat(11), "a".repeat(513),
            "é".repeat(257), "123456789012\n", "123456789012\uD800")) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking {
                withVaultPassword(input) { fail("rejected passphrase reached native call") }
            } }
        }
        runBlocking { withVaultPassword("é".repeat(256)) { assertEquals(512, it.size) } }
    }
}
