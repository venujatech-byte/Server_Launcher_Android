package dev.serverlauncher.data

import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ReviewedZipTest {
    @Test fun oneUnicodeBasenameRoundTripsWithObservedProgress() = runBlocking {
        val input = byteArrayOf(0,-1,16,17,18)
        val blocks = ArrayDeque(listOf(input.copyOfRange(0,2),input.copyOfRange(2,5)))
        val progress = mutableListOf<ULong>()
        val archive = reviewedZip("一.dat",5uL,{ blocks.removeFirstOrNull() ?: byteArrayOf() },{ progress += it })
        assertEquals(listOf(2uL,5uL),progress)
        ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            assertEquals("一.dat",zip.nextEntry.name)
            assertArrayEquals(input,zip.readBytes())
            assertNull(zip.nextEntry)
        }
    }

    @Test fun protectedShapeAndPrematureEofDoNotProduceAValidArchive() = runBlocking {
        suspend fun denied(name: String, size: ULong, read: suspend () -> ByteArray) {
            try { reviewedZip(name,size,read,{ }); fail("Invalid ZIP request should fail") }
            catch (_: IOException) { }
        }
        denied("../escape",2uL) { error("Should reject before reading") }
        denied("C:stream",2uL) { error("Should reject before reading") }
        denied("too-big",FILE_ZIP_LIMIT + 1uL) { error("Should reject before reading") }
        denied("short",1uL) { byteArrayOf() }
        val overrun = byteArrayOf(3,4)
        denied("overrun",1uL) { overrun }
        assertArrayEquals(byteArrayOf(0,0),overrun)
        denied("fragment-flood",2048uL) { byteArrayOf(1) }
    }

    @Test fun emptyRegularFileCreatesOneEmptyEntry() = runBlocking {
        val archive = reviewedZip("empty",0uL,{ byteArrayOf() },{ error("No bytes expected") })
        ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            assertEquals("empty",zip.nextEntry.name)
            assertEquals(-1,zip.read())
            assertNull(zip.nextEntry)
        }
    }
}
