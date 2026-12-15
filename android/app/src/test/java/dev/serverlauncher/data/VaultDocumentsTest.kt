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
        assertThrows(IOException::class.java) { verifyArchive(stalled, byteArrayOf(1)) }
    }

    @Test fun streamedReadbackRequiresEveryByteAndEndOfFileEvenWithShortReads() {
        val original = ByteArray(16_391) { (it % 251).toByte() }
        val partial = object : java.io.ByteArrayInputStream(original) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(37, len))
        }
        verifyArchive(partial, original)
        for (other in listOf(ByteArray(0), original.copyOf(original.size - 1), original + 0,
            original.copyOf().apply { this[8192]++ })) {
            assertThrows(IOException::class.java) { verifyArchive(other.inputStream(), original) }
        }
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
