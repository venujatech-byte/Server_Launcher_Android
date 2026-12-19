package dev.serverlauncher.ui.screens

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.TerminalKey

class TerminalHardwareEditTest {
    @Test fun recognizesOnlyTheDeliberatePhysicalControlAndLeftAltEditingSets() {
        for (letter in 'a'..'z') {
            assertEquals(letter.takeIf { it in "abefkuw" },
                terminalHardwareEdit(letter.code,true,false,false,false,false))
            assertEquals(letter.takeIf { it in "bf" },
                terminalHardwareEdit(letter.code,false,true,true,false,false))
        }
    }

    @Test fun excludesAltGrMixedModifiersAndNonAsciiKeys() {
        assertNull(terminalHardwareEdit('b'.code,false,true,false,false,false))
        assertNull(terminalHardwareEdit('b'.code,true,true,true,false,false))
        assertNull(terminalHardwareEdit('b'.code,true,false,false,true,false))
        assertNull(terminalHardwareEdit('b'.code,true,false,false,false,true))
        assertNull(terminalHardwareEdit('é'.code,true,false,false,false,false))
        assertNull(terminalHardwareEdit('b'.code,false,false,false,false,false))
    }

    @Test fun onlyFourNamedHorizontalChordsAreAccepted() {
        assertEquals(TerminalKey.CTRL_LEFT, terminalHorizontalShortcut(false, true, false, false, false, false))
        assertEquals(TerminalKey.CTRL_RIGHT, terminalHorizontalShortcut(true, true, false, false, false, false))
        assertEquals(TerminalKey.ALT_LEFT, terminalHorizontalShortcut(false, false, true, true, false, false))
        assertEquals(TerminalKey.ALT_RIGHT, terminalHorizontalShortcut(true, false, true, true, false, false))
        assertNull(terminalHorizontalShortcut(false, false, true, false, false, false)) // AltGr
        assertNull(terminalHorizontalShortcut(false, true, true, true, false, false))
        assertNull(terminalHorizontalShortcut(false, true, false, false, true, false))
        assertNull(terminalHorizontalShortcut(false, true, false, false, false, true))
        assertNull(terminalHorizontalShortcut(false, false, false, false, false, false))
    }

    @Test fun modifierReleaseOrAnotherArrowCannotDowngradeAHeldChord() {
        val hold = TerminalHorizontalHold()
        assertFalse(hold.plainDown(right = false, repeated = false, modified = true))
        assertTrue(hold.plainDown(right = true, repeated = false, modified = false))
        assertFalse(hold.plainDown(right = false, repeated = true, modified = false))
        assertTrue(hold.plainDown(right = true, repeated = true, modified = false))
        hold.up(right = false)
        assertFalse(hold.plainDown(right = false, repeated = true, modified = false))
        assertTrue(hold.plainDown(right = false, repeated = false, modified = false))
        assertFalse(hold.plainDown(right = false, repeated = true, modified = true))
        assertFalse(hold.plainDown(right = false, repeated = true, modified = false))
        hold.clear()
        assertFalse(hold.plainDown(right = true, repeated = true, modified = false))
    }
}
