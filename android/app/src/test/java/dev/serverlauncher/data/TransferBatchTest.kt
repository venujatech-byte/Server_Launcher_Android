package dev.serverlauncher.data

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TransferBatchTest {
    @Test fun onlyAReviewedSetOfDistinctNewNamesIsAccepted() {
        val taken = setOf("old.txt")
        assertTrue(uploadNamesAllowed("/srv",listOf("first","second"),taken))
        for (names in listOf(emptyList(),listOf("old.txt"),listOf("new","new"),listOf("abc/def"),
            List(MAX_BATCH_FILES + 1) { "doc$it" })) {
            assertFalse(uploadNamesAllowed("/srv",names,taken))
        }
        assertFalse(uploadNamesAllowed("/a/..",listOf("valid"),taken))
    }

    @Test fun estimatesNeverPretendUnknownSizesAreKnown() {
        assertNull(totalTransferSize(listOf(2uL,null)))
        assertNull(totalTransferSize(listOf(ULong.MAX_VALUE,1uL)))
        assertEquals(9uL,totalTransferSize(listOf(2uL,7uL)))
        assertNull(bytesPerSecond(100uL,999))
        assertEquals(512uL,bytesPerSecond(1024uL,2000))
    }

    @Test fun newItemsCannotBeAddedAfterApproval() = runBlocking {
        val input = mutableListOf(1,2)
        val sent = mutableListOf<Int>()
        var accepted = 0
        runTransferBatch(input,{ if (it == 0) input[1] = 3 },{ sent += it },{ accepted++ })
        assertEquals(listOf(1,2),sent)
        assertEquals(2,accepted)
    }

    @Test fun errorAndCancelAreTerminalForTheRemainingQueue() {
        for (error in listOf(IOException(),CancellationException())) {
            var accepted = 0
            val started = mutableListOf<Int>()
            assertThrows(error.javaClass) { runBlocking {
                runTransferBatch(listOf(1,2,3),{ started += it },{ if (it == 2) throw error },{ accepted++ })
            } }
            assertEquals(listOf(0,1),started)
            assertEquals(1,accepted)
        }
    }
}
