package dev.serverlauncher.data

import java.io.ByteArrayInputStream
import java.io.IOException
import kotlinx.coroutines.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisibleUploadContinuationTest {
    private enum class Window { Resumed, Started, Stopped }

    private class Visit {
        private val origin = Any()
        var window = Window.Resumed
        var unlocked = true
        var exactVisit = true
        var exactConfigAndPin = true
        var session = origin

        val upload = VisibleUploadContinuation(
            authorized = { unlocked && exactVisit && exactConfigAndPin && session === origin },
            focused = { window == Window.Resumed },
            visible = { window != Window.Stopped },
        )
    }

    @Test fun onlyAnAlreadyOpenPrivateUploadCanContinueAfterPause() {
        val opening = Visit()
        assertTrue(opening.upload.current())
        opening.window = Window.Started
        assertFalse(opening.upload.confirmedOpen())
        opening.window = Window.Resumed
        assertFalse(opening.upload.current())

        val notYetOpened = Visit()
        notYetOpened.window = Window.Started
        assertFalse(notYetOpened.upload.current())

        val sending = Visit()
        assertTrue(sending.upload.confirmedOpen())
        sending.window = Window.Started
        assertTrue(sending.upload.current())
        sending.window = Window.Resumed
        assertTrue(sending.upload.current())
    }

    @Test fun aRealStopDoesNotAuthorizeTheOldUploadAfterReturning() {
        val visit = Visit()
        assertTrue(visit.upload.confirmedOpen())
        visit.window = Window.Started
        assertTrue(visit.upload.current())
        visit.window = Window.Stopped
        assertFalse(visit.upload.current())
        visit.window = Window.Resumed
        assertFalse(visit.upload.current())
    }

    @Test fun everyOriginalAuthorizationIsStillRequiredWhenVisible() {
        for (revoke in listOf<(Visit) -> Unit>(
            { it.unlocked = false }, { it.exactVisit = false }, { it.exactConfigAndPin = false }, { it.session = Any() },
        )) {
            val visit = Visit()
            val original = visit.session
            assertTrue(visit.upload.confirmedOpen())
            visit.window = Window.Started
            revoke(visit)
            assertFalse(visit.upload.current())
            visit.window = Window.Resumed
            visit.session = original
            visit.unlocked = true
            visit.exactVisit = true
            visit.exactConfigAndPin = true
            assertFalse(visit.upload.current())
        }
    }

    @Test fun preparationIsSingleUseAndNeverRearmsAfterLoss() {
        val visit = Visit()
        assertTrue(visit.upload.confirmedOpen())
        assertFalse(visit.upload.confirmedOpen())
        assertFalse(visit.upload.current())
    }

    @Test fun realPumpContinuesAnOpenedUploadWhileVisibleAndPublishesExactlyOnce() = runBlocking {
        val visit = Visit()
        val payload = ByteArray(FILE_BLOCK_SIZE + 1) { 7 }
        val receipt = RemotePublishReceipt()
        val blocks = mutableListOf<Int>()
        var published = 0
        val total = pumpScopedUpload(payload.inputStream(),payload.size.toULong(),receipt,
            requireCurrent = { check(visit.upload.current()) },
            uploadOpened = { check(visit.upload.confirmedOpen()) },
            writeBlock = { blocks += it.size; visit.window = Window.Started },
            publish = { assertEquals(RemotePublishOutcome.Unconfirmed,receipt.outcome); published++ },
            discard = { error("acknowledged transport cannot be discarded") },
            progress = {})
        assertEquals(payload.size.toULong(),total)
        assertEquals(listOf(FILE_BLOCK_SIZE,1),blocks)
        assertEquals(1,published)
        assertEquals(RemotePublishOutcome.Acknowledged,receipt.outcome)
    }

    @Test fun stopOrOwnerLossPreventsAnotherProviderReadOrWireWrite() = runBlocking {
        for (lose in listOf<(Visit) -> Unit>({ it.window = Window.Stopped }, { it.unlocked = false })) {
            val visit = Visit()
            val payload = ByteArray(FILE_BLOCK_SIZE + 1)
            var reads = 0
            val input = object : ByteArrayInputStream(payload) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    reads++
                    return super.read(buffer,offset,length)
                }
            }
            val receipt = RemotePublishReceipt()
            var writes = 0
            var discards = 0
            val outcome = runCatching {
                pumpScopedUpload(input,payload.size.toULong(),receipt,
                    requireCurrent = { if (!visit.upload.current()) throw IOException("retired") },
                    uploadOpened = { check(visit.upload.confirmedOpen()) },
                    writeBlock = { writes++; lose(visit) },
                    publish = { error("lost approval cannot publish") },
                    discard = { discards++ },
                    progress = {})
            }
            assertTrue(outcome.exceptionOrNull() is IOException)
            assertEquals(1,reads)
            assertEquals(1,writes)
            // Existing best-effort cleanup stays limited to the same unpublished private part.
            assertEquals(1,discards)
            assertEquals(RemotePublishOutcome.NotAttempted,receipt.outcome)
        }
    }

    @Test fun cancellingTheOriginalJobWhilePublishAwaitsAnAckNeverRetriesOrDiscards() = runBlocking {
        val visit = Visit()
        val receipt = RemotePublishReceipt()
        val waiting = CompletableDeferred<Unit>()
        var publishes = 0
        var discards = 0
        val pump = launch {
            pumpScopedUpload(byteArrayOf(1).inputStream(),1uL,receipt,
                requireCurrent = { check(visit.upload.current()) },
                uploadOpened = { check(visit.upload.confirmedOpen()) },
                writeBlock = { visit.window = Window.Started },
                publish = { publishes++; waiting.complete(Unit); awaitCancellation() },
                discard = { discards++ },
                progress = {})
        }
        try { withTimeout(2_000L) { waiting.await() } }
        finally { pump.cancelAndJoin() }
        assertEquals(1,publishes)
        assertEquals(0,discards)
        assertEquals(RemotePublishOutcome.Unconfirmed,receipt.outcome)
    }
}
