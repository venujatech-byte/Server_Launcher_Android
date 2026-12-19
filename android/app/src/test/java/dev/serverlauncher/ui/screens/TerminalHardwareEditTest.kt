package dev.serverlauncher.ui.screens

import org.junit.Assert.*
import org.junit.Test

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
}
