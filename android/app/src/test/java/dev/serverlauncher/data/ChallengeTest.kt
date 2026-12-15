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

    @Test fun idleTimeoutUsesElapsedMonotonicTime() {
        assertFalse(idleExpired(60_009, 10, 1))
        assertTrue(idleExpired(60_010, 10, 1))
        assertFalse(idleExpired(60_010, 10, 5))
    }
}
