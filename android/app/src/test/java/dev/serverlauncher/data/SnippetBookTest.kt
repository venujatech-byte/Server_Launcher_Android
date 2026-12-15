package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class SnippetBookTest {
    private val sample = Snippet.blank().copy(name = "Release", group = "Tools", source = "printf ok", directory = "Project directory")

    @Test fun distinguishesSingleLineCommandsAndMultilineScripts() {
        val script = Snippet.imported("#!/usr/bin/env python3\r\nprint('ok')\r\n")
        assertEquals(Interpreter.Python, script.interpreter)
        assertTrue(script.valid(script = true, saving = false))
        assertFalse(script.valid(script = false, saving = false))
        assertFalse(script.valid(script = true, saving = true))
        assertFalse(script.source.contains('\r'))
        assertTrue(sample.matches("  tools"))
    }

    @Test fun invalidSourceAndEscapingDirectoriesAreRejected() {
        for (bad in listOf("\u202eprintf", "a\u0000b", "x\ry", "€".repeat(11000), "", "\u200f", "a\u2028b")) {
            assertFalse(sample.copy(source = bad).valid(script = true, saving = true))
        }
        assertFalse(sample.copy(directory = "ok/../other").valid(true, true))
        assertTrue(sample.copy(source = "a".repeat(32768)).valid(true, true))
    }

    @Test fun updatesAreByStableIdAndCorruptBooksCannotBeRewritten() {
        val new = SnippetBook.decode(null, false)
        val first = checkNotNull(new.replacement(sample, false, false))
        val saved = SnippetBook.decode(first, false)
        val edited = sample.copy(name = "Retitled", favorite = true)
        assertEquals(listOf(edited), SnippetBook.decode(saved.replacement(edited, false, false), false).entries)
        assertEquals(first, saved.original)
        assertNull(saved.replacement(sample, false, true))
        val duplicate = first.dropLast(1) + "," + first.drop(1)
        assertThrows(IllegalArgumentException::class.java) { SnippetBook.decode(duplicate, false) }
        assertThrows(IllegalArgumentException::class.java) { SnippetBook.decode("[{}]", false) }
    }
}
