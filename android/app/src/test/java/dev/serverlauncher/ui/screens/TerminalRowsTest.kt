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
                val restored = terminalRows(chunks).joinToString("\n") { it.render().text }
                assertEquals(text.removeSuffix("\n"),restored)
            }
        }
    }

    @Test fun appendingAndEvictingPacketsOnlyShowTheCurrentTailInOrder() {
        val first = TerminalChunk(12,"old\nprom")
        val middle = TerminalChunk(13,"pt")
        val last = TerminalChunk(14,"\n\nfresh")
        val before = terminalRows(listOf(first,middle))
        assertEquals(listOf("old","prompt"),before.map { it.render().text })
        val extended = terminalRows(listOf(first,middle,last))
        assertEquals(listOf("old","prompt\n","fresh"),extended.map { it.render().text })
        assertEquals(before.map { it.key },extended.take(2).map { it.key })
        val trimmed = terminalRows(listOf(middle,last))
        assertEquals(listOf("pt\n","fresh"),trimmed.map { it.render().text })
        assertEquals(extended.last().key,trimmed.last().key)
        assertEquals(2,trimmed.map { it.key }.distinct().size)
        assertTrue(terminalRows(emptyList()).isEmpty())
    }

    @Test fun colorsFollowUtf16SlicesWithoutStylingTheInsertedRowBreak() {
        val first = TerminalChunk(0,"A😃\nBC",listOf(TerminalPaintRange(1,5,3)))
        val second = TerminalChunk(1,"Z",listOf(TerminalPaintRange(0,1,10)))
        val rows = terminalRows(listOf(first,second))
        assertEquals(listOf("A😃","BCZ"),rows.map { it.render().text })
        assertEquals(listOf(TerminalPaintRange(1,3,3)),rows.first().render().colors)
        assertEquals(listOf(TerminalPaintRange(0,1,3),TerminalPaintRange(2,3,10)),rows.last().render().colors)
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

    @Test fun hostCarriageReturnsOverwriteColumnsAcrossEveryPacketBoundary() {
        val text = "before\r\n123456\rQ\rABC\r\nafter"
        for (split in 0..text.length) {
            val chunks = listOf(TerminalChunk(0,text.take(split)),TerminalChunk(1,text.substring(split)))
            assertEquals("before\nABC456\nafter",terminalRows(chunks).joinToString("\n") { it.render().text })
        }
    }

    @Test fun rewrittenColumnsTakeTheNewHostColorWithoutRecoloringTheSuffix() {
        val original = TerminalChunk(0,"ABCD",listOf(TerminalPaintRange(0,4,2)))
        val update = TerminalChunk(1,"\rxY",listOf(TerminalPaintRange(2,3,3)))
        val row = terminalRows(listOf(original,update)).single()
        assertEquals(terminalRows(listOf(original)).single().key,row.key)
        assertEquals("xYCD",row.render().text)
        assertEquals(listOf(TerminalPaintRange(1,2,3),TerminalPaintRange(2,4,2)),row.render().colors)
    }

    @Test fun linesWithUncertainWidthsStayInReceiveOrder() {
        val packet = TerminalChunk(5,"cut prefix\rx\r\n東京\ry\nwide\tfield\rz\nclear\rA")
        val output = terminalRows(listOf(packet)).map { it.render().text }
        assertEquals(listOf("x\n東京y\nwide\tfieldz","Alear"),output)
    }

    @Test fun aTruncatedFirstLineCanResumeAtObservedColumnZero() {
        val pending = TerminalChunk(40,"old tail\r")
        assertEquals("old tail",terminalRows(listOf(pending)).single().render().text)
        val next = TerminalChunk(41,"27%\r29")
        assertEquals("29%",terminalRows(listOf(pending,next)).single().render().text)
    }

    @Test fun oneLongLineUsesAtMostTheRetainedPacketBytes() {
        val fragments = List(15) { index -> TerminalChunk(index.toLong(), "x".repeat(4099)) }
        val rows = terminalRows(fragments)
        assertEquals(1,rows.size)
        assertEquals(15 * 4099,rows.single().render().text.length)
    }
}
