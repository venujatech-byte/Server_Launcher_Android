package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class ReviewGateTest {
    @Test fun completionIsSingleUseEvenAfterRetirementOrStaleAction() {
        val gate = ReviewGate(0)
        assertTrue(gate.admit(1, true))
        gate.retire()
        assertTrue(gate.finish())
        gate.retire()
        assertFalse(gate.finish())
        assertFalse(gate.admit(2, true))
        val dismissed = ReviewGate(0)
        assertTrue(dismissed.finish())
        assertFalse(dismissed.admit(1, true))
        assertFalse(dismissed.finish())
    }

    @Test fun signedOffOnceAndOnlyWhenStillCurrent() {
        val gate = ReviewGate(1000)
        assertTrue(gate.admit(1200, true))
        assertFalse(gate.admit(1201, true))
        val background = ReviewGate(1000)
        background.retire()
        assertFalse(background.admit(1001, true))
        val stale = ReviewGate(1000)
        assertFalse(stale.admit(1100, false))
        assertFalse(stale.admit(1200, true))
        assertFalse(ReviewGate(1000).admit(1000 + ReviewGate.WINDOW, true))
        assertFalse(ReviewGate(1000).admit(999, true))
    }

    @Test fun incompleteOrTruncatedDataIsNotSuccess() {
        assertEquals(ActivityResultCode.Success, ExecutionOutput(exitCode = 0).outcome)
        assertEquals(ActivityResultCode.Warning, ExecutionOutput().outcome)
        assertEquals(ActivityResultCode.Warning, ExecutionOutput(exitCode = 0, truncated = true).outcome)
        assertEquals(ActivityResultCode.Warning, ExecutionOutput(exitCode = 0, issue = "unknown").outcome)
        assertEquals(ActivityResultCode.Failed, ExecutionOutput(exitCode = 1).outcome)
    }

    @Test fun outputIsBoundedWithoutSplittingSurrogatesOrDroppingCharacters() {
        assertEquals("\\udb40\\udc01\\u2028\\ud834!", readableOutput("\udb40\udc01\u2028\ud834!"))
        assertTrue(outputChunks("\ud834".repeat(8000)).all { it.length <= 1024 })
        val clean = "Info\tReady\n→ available 🟢"
        assertSame(clean, readableOutput(clean))
        assertTrue(outputChunks("").isEmpty())
        assertEquals(listOf("sample"), outputChunks("sample"))
        assertEquals("\\u0000\\u007f\\u0085\\u00ad\\u200b", readableOutput("\u0000\u007f\u0085\u00ad\u200b"))
        val raw = "\n" + "a".repeat(1022) + "🚀".repeat(5000) + "\n".repeat(8000) + "end"
        val pieces = outputChunks(raw)
        assertEquals(raw, pieces.joinToString(""))
        assertTrue(pieces.all { it.length <= 1025 && !it.last().isHighSurrogate() && it.count { ch -> ch == '\n' } <= 24 })
        assertEquals("ok\\u001b[1m\\u202e\n", readableOutput("ok\u001b[1m\u202e\n"))
    }
}
