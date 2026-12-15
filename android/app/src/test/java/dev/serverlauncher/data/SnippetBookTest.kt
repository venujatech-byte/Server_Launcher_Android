package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class SnippetBookTest {
    @Test fun runtimeFolderPrefillsTermuxOnlyAndNeverReplacesAnExplicitEdit() {
        val home = "apps/example"
        assertEquals(home, consoleDirectory(true, null, home, emptyMap()))
        assertEquals("", consoleDirectory(false, null, home, emptyMap()))
        assertEquals("", consoleDirectory(true, "debian", home, emptyMap()))
        val edits = mapOf("" to "", "debian" to "/root/site")
        assertEquals("", consoleDirectory(true, null, home, edits))
        assertEquals("/root/site", consoleDirectory(true, "debian", home, edits))
        assertEquals("", consoleDirectory(true, "ubuntu", home, edits))
    }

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
        val hidden = "a\udb40\udc01b"
        assertFalse(sample.copy(source = hidden).valid(true, false))
        assertFalse(sample.copy(directory = hidden).valid(true, true))
        assertFalse(sample.copy(name = "x\ud800").valid(true, true))
        assertTrue(sample.copy(source = "echo 🚀").valid(false, true))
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
