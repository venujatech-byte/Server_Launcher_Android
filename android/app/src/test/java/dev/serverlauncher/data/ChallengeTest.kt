package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class ChallengeTest {
    @Test fun challengeIsOneShotAndCannotBeReplaced() {
        var count = 0
        val prompt = Challenge { 4L }
        assertTrue(prompt.begin { count++ })
        assertFalse(prompt.begin { count += 100 })
        assertTrue(prompt.finish(true))
        assertFalse(prompt.finish(true))
        assertEquals(1, count)
    }

    @Test fun staleCancelledAndFutureRequestsCannotUnlock() {
        var time = 100L
        val prompt = Challenge { time }
        assertTrue(prompt.begin { fail() })
        assertFalse(prompt.finish(false))
        assertFalse(prompt.finish(true))
        assertTrue(prompt.begin { fail() })
        time += 90_001L
        assertFalse(prompt.finish(true))
        assertTrue(prompt.begin { fail() })
        time = 50L
        assertFalse(prompt.finish(true))
    }

    @Test fun keyguardApprovalWaitsForResumeAndRunsOnce() {
        var count = 0
        val prompt = Challenge { 0L }
        assertFalse(prompt.holdForPrompt())
        assertTrue(prompt.begin { count++ })
        assertTrue(prompt.holdForPrompt())
        assertNull(prompt.result(true, false) { fail() })
        assertTrue(prompt.awaitingResume)
        assertEquals(0, count)
        assertFalse(prompt.begin { fail() })
        assertEquals(true, prompt.result(true, true) { fail() })
        assertFalse(prompt.awaitingResume)
        assertFalse(prompt.expiredAfterStop)
        assertNull(prompt.result(true, true) { fail() })
        assertEquals(1, count)
    }

    @Test fun cancellationRelocksOnlyWhenThePromptSpannedAStop() {
        var locked = 0
        val prompt = Challenge { 0L }
        assertTrue(prompt.begin { fail() })
        assertEquals(false, prompt.result(false, true) { locked++ })
        assertEquals(0, locked)
        assertTrue(prompt.begin { fail() })
        assertTrue(prompt.holdForPrompt())
        assertEquals(false, prompt.result(false, false) { locked++ })
        assertEquals(1, locked)
        assertNull(prompt.result(true, true) { fail() })
    }

    @Test fun staleOrInterruptedApprovalCannotSurviveBackgrounding() {
        var time = 0L
        var locked = false
        val prompt = Challenge { time }
        assertTrue(prompt.begin { fail() })
        assertTrue(prompt.holdForPrompt())
        assertNull(prompt.result(true, false) { fail() })
        time += 90_001L
        assertTrue(prompt.expiredAfterStop)
        assertEquals(false, prompt.result(true, true) { locked = true })
        assertTrue(locked)
        assertTrue(prompt.begin { fail() })
        assertNull(prompt.result(true, false) { fail() })
        assertFalse(prompt.holdForPrompt())
        assertNull(prompt.result(true, true) { fail() })
    }

    @Test fun idleTimeoutUsesElapsedMonotonicTime() {
        assertFalse(idleExpired(60_009, 10, 1))
        assertTrue(idleExpired(60_010, 10, 1))
        assertFalse(idleExpired(60_010, 10, 5))
    }
}
