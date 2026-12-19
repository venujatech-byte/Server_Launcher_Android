package dev.serverlauncher.data

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.RemoteFileException

class RemotePublishReceiptTest {
    @Test fun anAcknowledgedItemStaysConfirmedWhenTheWaiterLosesOwnership() = runBlocking {
        val receipt = RemotePublishReceipt()
        receipt.acknowledge { assertEquals(RemotePublishOutcome.Unconfirmed, receipt.outcome) }
        assertEquals(ActivityResultCode.Success, receipt.outcome.whenWaitStops { error("owner already left") })
        val duplicate = runCatching { receipt.acknowledge { fail("must not publish twice") } }
        assertTrue(duplicate.exceptionOrNull() is IllegalStateException)
        assertEquals(RemotePublishOutcome.Acknowledged, receipt.outcome)
    }

    @Test fun lossBeforeAckIsUnconfirmedAndCannotBeResent() = runBlocking {
        for (error in listOf(CancellationException(), RemoteFileException.TimedOut(),
            RemoteFileException.Unavailable(), RemoteFileException.Failed())) {
            val receipt = RemotePublishReceipt()
            assertSame(error, runCatching { receipt.acknowledge { throw error } }.exceptionOrNull())
            assertEquals(ActivityResultCode.Warning, receipt.outcome.whenWaitStops { true })
            assertTrue(runCatching { receipt.acknowledge { fail("no retry") } }
                .exceptionOrNull() is IllegalStateException)
            assertEquals(RemotePublishOutcome.Unconfirmed, receipt.outcome)
        }
    }

    @Test fun theSinglePublishClaimCannotBeStolenWhileTheAckIsPending() = runBlocking {
        val receipt = RemotePublishReceipt()
        val hold = CompletableDeferred<Unit>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) { receipt.acknowledge { hold.await() } }
        try {
            assertEquals(RemotePublishOutcome.Unconfirmed, receipt.outcome)
            assertTrue(runCatching { receipt.acknowledge { fail("no second publish") } }
                .exceptionOrNull() is IllegalStateException)
        } finally {
            hold.complete(Unit)
            first.join()
        }
        assertEquals(RemotePublishOutcome.Acknowledged, receipt.outcome)
    }

    @Test fun aDefiniteFailureAndANotAttemptedPublishKeepTheExistingFallback() = runBlocking {
        val receipt = RemotePublishReceipt()
        assertNull(receipt.outcome.whenWaitStops { true })
        assertNull((null as RemotePublishOutcome?).whenWaitStops { true }) // A download has no remote publish ACK.
        assertEquals(ActivityResultCode.Warning, receipt.outcome.whenWaitStops { false })
        assertTrue(runCatching { receipt.acknowledge { throw RemoteFileException.Exists() } }
            .exceptionOrNull() is RemoteFileException.Exists)
        assertEquals(RemotePublishOutcome.Rejected, receipt.outcome)
        assertNull(receipt.outcome.whenWaitStops { true }) // Caller handles the original error.
    }
}
