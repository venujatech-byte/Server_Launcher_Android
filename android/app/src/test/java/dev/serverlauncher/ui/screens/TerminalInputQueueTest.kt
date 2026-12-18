package dev.serverlauncher.ui.screens

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.TerminalKey

class TerminalInputQueueTest {
    @Test fun textAndKeysKeepTheirExplicitOrder() {
        val pending = TerminalInputQueue()
        val text = TerminalWrite.Text("note".encodeToByteArray())
        val enter = TerminalWrite.Key(TerminalKey.ENTER)
        assertTrue(pending.offer(text))
        assertTrue(pending.offer(enter))
        assertSame(text,pending.take())
        assertSame(enter,pending.take())
        assertNull(pending.take())
        text.discard()
        assertTrue(text.bytes.all { it == 0.toByte() })
    }

    @Test fun queueClearsOnRetirementAndRefusesEitherOverflowLimit() {
        val pending = TerminalInputQueue()
        val accepted = List(8) { TerminalWrite.Text(ByteArray(1024) { 94 }) }
        for (text in accepted) assertTrue(pending.offer(text))
        val refused = TerminalWrite.Text(byteArrayOf(27))
        assertFalse(pending.offer(refused))
        assertTrue(refused.bytes.all { it == 0.toByte() })
        pending.clear()
        assertTrue(accepted.all { text -> text.bytes.all { it == 0.toByte() } })
        assertNull(pending.take())
        repeat(64) { assertTrue(pending.offer(TerminalWrite.Key(TerminalKey.ENTER))) }
        assertFalse(pending.offer(TerminalWrite.Key(TerminalKey.ENTER)))
    }

    @Test fun imeCompositionSendsOnceOnCommitAndRejectsMultilineAndStaleValues() {
        var current = true
        val sent = mutableListOf<String>()
        val ime = TerminalImeText({ current },sent::add)
        assertTrue(ime.compose("pre"))
        assertTrue(ime.compose("東京🌍"))
        assertTrue(sent.isEmpty())
        assertTrue(ime.eraseComposition())
        assertTrue(ime.finish())
        assertTrue(ime.finish())
        assertEquals(listOf("東京"),sent)
        assertTrue(ime.compose("partial"))
        assertTrue(ime.commit("final"))
        assertTrue(ime.finish())
        assertFalse(ime.commit("a\nb"))
        assertFalse(ime.commit("λ".repeat(513)))
        assertFalse(ime.commit("\u202E"))
        assertTrue(ime.compose("stale"))
        current = false
        assertFalse(ime.finish())
        assertFalse(ime.commit("late"))
        assertEquals(listOf("東京","final"),sent)
    }

    @Test fun newlineCannotAcceptOrEraseCompositionAndRefusalsBlockFinish() {
        val sent = mutableListOf<String>()
        var canSend = true
        val ime = TerminalImeText({ true }) { text -> canSend && sent.add(text) }
        assertTrue(ime.compose("status"))
        assertFalse(ime.commit("\n"))
        assertTrue(ime.unresolved)
        assertTrue(sent.isEmpty())
        assertTrue(ime.finish())
        assertTrue(ime.finish())
        assertEquals(listOf("status"),sent)
        assertFalse(ime.commit("blocked\ninput"))
        assertFalse(ime.finish())
        assertTrue(ime.unresolved)
        assertTrue(ime.compose("retry"))
        canSend = false
        assertFalse(ime.finish())
        assertFalse(ime.finish())
        canSend = true
        assertTrue(ime.commit("fresh"))
        assertTrue(ime.finish())
        assertFalse(ime.unresolved)
        assertEquals(listOf("status","fresh"),sent)
    }
}
