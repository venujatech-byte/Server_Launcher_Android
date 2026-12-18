package dev.serverlauncher.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalRowsTest {
    @Test fun arbitraryFragmentBoundariesDoNotTurnIntoVisualNewlines() {
        for (text in listOf("", "\n", "\n\n", "demo@host$ ", "first\n\n  last\t\n", "λ東京\n\n中")) {
            for (first in 0..text.length) for (second in first..text.length) {
                val fragments = listOf(text.take(first),text.substring(first,second),text.substring(second))
                val chunks = fragments.mapIndexed { index, fragment -> TerminalChunk(index.toLong(),fragment) }
                val restored = terminalRows(chunks).joinToString("\n") { it.display() }
                assertEquals(text.removeSuffix("\n"),restored)
            }
        }
    }

    @Test fun appendingAndEvictingPacketsOnlyShowTheCurrentTailInOrder() {
        val first = TerminalChunk(12,"old\nprom")
        val middle = TerminalChunk(13,"pt")
        val last = TerminalChunk(14,"\n\nfresh")
        val before = terminalRows(listOf(first,middle))
        assertEquals(listOf("old","prompt"),before.map { it.display() })
        val extended = terminalRows(listOf(first,middle,last))
        assertEquals(listOf("old","prompt\n","fresh"),extended.map { it.display() })
        assertEquals(before.map { it.key },extended.take(2).map { it.key })
        val trimmed = terminalRows(listOf(middle,last))
        assertEquals(listOf("pt\n","fresh"),trimmed.map { it.display() })
        assertEquals(extended.last().key,trimmed.last().key)
        assertEquals(2,trimmed.map { it.key }.distinct().size)
        assertTrue(terminalRows(emptyList()).isEmpty())
    }

    @Test fun colorsFollowUtf16SlicesWithoutStylingTheInsertedRowBreak() {
        val first = TerminalChunk(0,"A😃\nBC",listOf(TerminalPaintRange(1,5,3)))
        val second = TerminalChunk(1,"Z",listOf(TerminalPaintRange(0,1,10)))
        val rows = terminalRows(listOf(first,second))
        assertEquals(listOf("A😃","BCZ"),rows.map { it.display() })
        assertEquals(listOf(TerminalPaintRange(1,3,3)),rows.first().colors())
        assertEquals(listOf(TerminalPaintRange(0,1,3),TerminalPaintRange(2,3,10)),rows.last().colors())
    }

    @Test fun invalidPaletteBoundsOverlapsAndBrokenSurrogatesArePlain() {
        val text = "a😃z"
        fun range(start: Int, end: Int, color: Int = 2) = TerminalPaintRange(start,end,color)
        assertEquals(listOf(range(1,3)),checkedTerminalColors(text,listOf(range(1,3))))
        for (invalid in listOf(
            listOf(range(-1,2)),listOf(range(1,5)),listOf(range(1,2)),listOf(range(2,4)),
            listOf(range(1,3,17)),listOf(range(0,3),range(1,3)),List(65) { range(0,1) },
        )) assertTrue(checkedTerminalColors(text,invalid).isEmpty())
    }

    @Test fun oneLongLineUsesAtMostTheRetainedPacketBytes() {
        val fragments = List(15) { index -> TerminalChunk(index.toLong(), "x".repeat(4099)) }
        val rows = terminalRows(fragments)
        assertEquals(1,rows.size)
        assertEquals(15 * 4099,rows.single().display().length)
    }
}
