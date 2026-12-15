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
        assertEquals(size, sendBlocks(source.inputStream(), size, { blocks += it.copyOf() }) { acknowledgements += it })
        assertEquals(listOf(32768uL, 65536uL, size), acknowledgements)
        val output = ByteArrayOutputStream()
        assertEquals(size, receiveBlocks(output, null, { blocks.removeFirstOrNull() ?: byteArrayOf() }) {})
        assertArrayEquals(source, output.toByteArray())
    }

    @Test fun aChangedDocumentIsNotAcceptedAsComplete() {
        assertThrows(IOException::class.java) { runBlocking {
            val stalled = object : java.io.InputStream() {
                override fun read(): Int = error("unexpected scalar read")
                override fun read(bytes: ByteArray, off: Int, len: Int): Int = 0
            }
            sendBlocks(stalled, null, { fail("must not send an empty block") }) {}
        } }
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

    @Test fun shortReadsUseOneWritePerBlockAndVerifyEof() = runBlocking {
        val data = ByteArray(FILE_BLOCK_SIZE * 2 + 37) { it.toByte() }
        fun fragments() = object : java.io.ByteArrayInputStream(data) {
            override fun read(bytes: ByteArray, off: Int, len: Int) = super.read(bytes,off,minOf(4093,len))
        }
        val output = ByteArrayOutputStream()
        val writes = mutableListOf<Int>()
        val total = sendBlocks(fragments(),data.size.toULong(), { writes += it.size; output.write(it) }) {}
        assertEquals(data.size.toULong(),total)
        assertEquals(listOf(FILE_BLOCK_SIZE,FILE_BLOCK_SIZE,37),writes)
        assertArrayEquals(data,output.toByteArray())
        writes.clear()
        sendBlocks(fragments(),null,{ writes += it.size }) {}
        assertEquals(4093,writes.first())
        assertThrows(IOException::class.java) { runBlocking {
            sendBlocks(fragments(),FILE_BLOCK_SIZE.toULong(),{}) {}
        } }
        Unit
    }

    @Test fun stalledProviderCannotLoopWhileCombiningReads() {
        var reads = 0
        val input = object : java.io.InputStream() {
            override fun read(): Int = error("unexpected scalar read")
            override fun read(bytes: ByteArray, off: Int, len: Int): Int = when (++reads) {
                1 -> 1
                2 -> 0
                else -> error("read after stall")
            }
        }
        assertThrows(IOException::class.java) { runBlocking {
            sendBlocks(input,5uL,{ fail("partial write") }) {}
        } }
        assertEquals(2,reads)
    }

    @Test fun borrowedBufferIsStableUntilTheWriteCompletes() = runBlocking {
        val source = ByteArray(FILE_BLOCK_SIZE * 2 + 9) { (it / FILE_BLOCK_SIZE).toByte() }
        var count = 0
        var first: ByteArray? = null
        sendBlocks(source.inputStream(),source.size.toULong(), { block ->
            kotlinx.coroutines.yield()
            assertTrue(block.all { it.toInt() == count })
            when (count) {
                0 -> first = block
                1 -> assertSame(first,block)
                2 -> assertEquals(9,block.size)
            }
            count++
        }) {}
        assertEquals(3,count)
    }

    @Test fun relayUsesOneAcknowledgedBlockAtATime() = runBlocking {
        val events = mutableListOf<String>()
        val blocks = ArrayDeque(listOf(byteArrayOf(0,-1),byteArrayOf(2),byteArrayOf()))
        val total = relayBlocks(3uL, { events += "read"; blocks.removeFirst() },
            { events += "write:" + it.size }) { events += "ack:" + it }
        assertEquals(3uL,total)
        assertEquals(listOf("read","write:2","ack:2","read","write:1","ack:3","read"),events)
    }

    @Test fun cancellationNeverReportsUnacknowledgedRelayedBytes() {
        var received = 0
        var done = 0uL
        assertThrows(CancellationException::class.java) { runBlocking {
            relayBlocks(4uL,{ ++received; byteArrayOf(5,6) },
                { if (received == 2) throw CancellationException() }) { done = it }
        } }
        assertEquals(2uL,done)
        assertEquals(2,received)
    }

    @Test fun destinationCannotEscapeOrExceedRemoteLimits() {
        for (path in listOf("",".","documents","/doc/..","/doc//nested","/bad/","/a/./b","//"))
            assertFalse(validDestination(path,"note"))
        assertFalse(validDestination("/ok","../other"))
        assertFalse(validDestination("/" + List(20) { "a".repeat(220) }.joinToString("/"),"note"))
        assertTrue(validDestination("/","note"))
        assertTrue(validDestination("/data/two words","note"))
    }

    @Test fun permissionsOnlyRemoveGrantsAndKeepOwnerRead() {
        assertTrue(canRestrictMode(420u,384u)) // 0644 to 0600
        assertTrue(canRestrictMode(384u,256u))
        assertFalse(canRestrictMode(384u,420u))
        assertFalse(canRestrictMode(384u,128u))
        assertFalse(canRestrictMode(384u,384u))
        assertFalse(canRestrictMode(0xfffu,256u))
    }
}
