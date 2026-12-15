package dev.serverlauncher.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DocumentPumpTest {
    @Test fun onlyOneSafeDocumentNameIsAccepted() {
        listOf("", ".", "..", " ", "a\\b", "a/b", "one\nnext", "fo\u202eo", "\uD800",
            "é".repeat(128)).forEach { assertFalse(validFileName(it)) }
        assertEquals("/project/notes 1.txt", childPath("/project", "notes 1.txt"))
        assertEquals("/two", childPath("/", "two"))
        assertEquals("/", parentFolder("/one"))
        assertNull(parentFolder("/"))
        assertEquals("/one", parentFolder("/one/two"))
    }

    @Test fun uploadsAndDownloadsInBoundedBinaryBlocks() = runBlocking {
        val source = ByteArray(FILE_BLOCK_SIZE * 2 + 3) { (it % 256).toByte() }
        val blocks = ArrayDeque<ByteArray>()
        val acknowledgements = mutableListOf<ULong>()
        val size = source.size.toULong()
        assertEquals(size, sendBlocks(source.inputStream(), size, { blocks += it }) { acknowledgements += it })
        assertEquals(listOf(32768uL, 65536uL, size), acknowledgements)
        val output = ByteArrayOutputStream()
        assertEquals(size, receiveBlocks(output, null, { blocks.removeFirstOrNull() ?: byteArrayOf() }) {})
        assertArrayEquals(source, output.toByteArray())
    }

    @Test fun aChangedDocumentIsNotAcceptedAsComplete() {
        assertThrows(IOException::class.java) { runBlocking {
            sendBlocks(byteArrayOf(1).inputStream(), 2uL, {}) {}
        } }
        assertThrows(IOException::class.java) { runBlocking {
            receiveBlocks(ByteArrayOutputStream(), 3uL, { byteArrayOf() }) {}
        } }
        assertThrows(IOException::class.java) { runBlocking {
            receiveBlocks(ByteArrayOutputStream(), null, { ByteArray(FILE_BLOCK_SIZE + 1) }) {}
        } }
    }

    @Test fun failedOrCancelledWritesAreNeverCounted() {
        var progress = 0uL
        assertThrows(CancellationException::class.java) { runBlocking {
            sendBlocks(byteArrayOf(1).inputStream(), null, { throw CancellationException() }) { progress = it }
        } }
        assertEquals(0uL, progress)
    }
}
