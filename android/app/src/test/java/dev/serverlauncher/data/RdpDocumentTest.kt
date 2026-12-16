package dev.serverlauncher.data

import java.io.InputStream
import org.junit.Assert.*
import org.junit.Test

class RdpDocumentTest {
    private val owner = Any()
    private fun sample() = RdpDocument(owner, 12)

    @Test fun exactLimitAndShortBinaryAreNeverPaddedOrRepeated() {
        for (size in listOf(1, 8191, 8192, 8193, RDP_FILE_LIMIT)) {
            val source = ByteArray(size) { it.toByte() }
            val document = sample()
            document.read(source.inputStream())
            assertEquals(size, document.size)
            assertArrayEquals(source, document.take(owner, 12))
            assertNull(document.take(owner, 13))
        }
    }

    @Test fun emptyOversizedAndLyingProvidersFailClosedWithoutReleasingAPrefix() {
        fun invalid(n: Int) = object : InputStream() {
            override fun read() = error("No scalar reads")
            override fun read(b: ByteArray, off: Int, len: Int) = n
        }
        for (input in listOf(byteArrayOf().inputStream(), ByteArray(RDP_FILE_LIMIT + 1).inputStream(),
            invalid(0), invalid(8193), invalid(-2))) {
            val document = sample()
            assertThrows(IllegalStateException::class.java) { document.read(input) }
            assertNull(document.take(owner, 12))
        }
    }

    @Test fun wrongOwnerOrDeadlineConsumesTheApproval() {
        for ((session, now) in listOf(null to 12L, Any() to 12L, owner to 11L, owner to 12 + RDP_FILE_LIFETIME)) {
            val document = sample()
            document.read(byteArrayOf(9).inputStream())
            assertNull(document.take(session, now))
            assertNull(document.take(owner, 12))
        }
    }

    @Test fun revokingABlockedReaderClearsPartAndRejectsLateBytes() {
        val document = sample()
        var held: ByteArray? = null
        val input = object : InputStream() {
            override fun read() = error("No scalar reads")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                held = b
                if (document.size != 0) document.close()
                b[off] = 7
                return 1
            }
        }
        assertThrows(IllegalStateException::class.java) { document.read(input) }
        assertTrue(checkNotNull(held).all { it == 0.toByte() })
        assertNull(document.take(owner, 12))
    }
}
