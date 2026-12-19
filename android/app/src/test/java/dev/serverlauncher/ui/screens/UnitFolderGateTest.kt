package dev.serverlauncher.ui.screens

import org.junit.Assert.*
import org.junit.Test

class UnitFolderGateTest {
    @Test fun onlyTheOriginalForegroundFilesVisitAndSshOwnerCanReadOrPublish() {
        val owner = Any()
        val gate = UnitFolderGate("host-one",owner)
        assertTrue(gate.allows("host-one",owner,true,true,true,true))
        assertFalse(gate.allows("host-two",owner,true,true,true,true))
        assertFalse(gate.allows("host-one",Any(),true,true,true,true))
        assertFalse(gate.allows("host-one",null,true,true,true,true))
        assertFalse(gate.allows("host-one",owner,false,true,true,true))
        assertFalse(gate.allows("host-one",owner,true,false,true,true))
        assertFalse(gate.allows("host-one",owner,true,true,false,true))
        assertFalse(gate.allows("host-one",owner,true,true,true,false))
    }
}
