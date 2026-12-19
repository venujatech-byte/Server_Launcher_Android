package dev.serverlauncher.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.RemoteFileException

class UploadPublicationTest {
    @Test fun ownerLossBeforePublicationUsesOnlyTheOriginalDiscard() = runBlocking {
        val receipt = RemotePublishReceipt()
        val events = mutableListOf<String>()
        val result = runCatching {
            publishOpenedUpload(receipt, write = { events += "write"; 42uL },
                publish = { fail("no live approval") }, discard = { events += "discard" },
                beforePublish = { events += "check"; throw CancellationException() })
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(listOf("write", "check", "discard"), events)
        assertEquals(RemotePublishOutcome.NotAttempted, receipt.outcome)
    }

    @Test fun aLostFinalAckDoesNotDiscardOrPublishAgain() = runBlocking {
        val receipt = RemotePublishReceipt()
        val events = mutableListOf<String>()
        val result = runCatching {
            publishOpenedUpload(receipt, write = { events += "write"; 42uL },
                publish = { events += "publish"; throw RemoteFileException.TimedOut() },
                discard = { fail("the remote server may already have published") },
                beforePublish = { events += "check" })
        }
        assertTrue(result.exceptionOrNull() is RemoteFileException.TimedOut)
        assertEquals(listOf("write", "check", "publish"), events)
        assertEquals(RemotePublishOutcome.Unconfirmed, receipt.outcome)
    }
}
