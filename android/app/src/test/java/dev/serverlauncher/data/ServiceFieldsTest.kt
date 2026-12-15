package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class ServiceFieldsTest {
    @Test fun filteredSnapshotContainsOnlyMatchingLinesAndPreservesEmptySearch() {
        val raw = "alpha\r\nError 503\r\nwarm\nERROR 503\n"
        assertSame(raw, filterJournal(raw, "   "))
        assertEquals("Error 503\nERROR 503", filterJournal(raw, " error "))
        assertEquals("", filterJournal(raw, "404"))
    }

    @Test fun parseExactStatusAndNeverTreatTransitionAsInactive() {
        val fields = serviceFields("Description=job=sync\nMainPID=31\nMainPID=44\nAfter=\nIgnore this\n")
        assertEquals(mapOf("Description" to "job=sync", "MainPID" to "31"), fields)
        assertFalse(ServiceState.Inactive.accepts("activating"))
        assertTrue(ServiceState.Failed.accepts("failed"))
        assertFalse(ServiceState.Active.accepts("inactive"))
    }

    @Test fun unsetCountersAndMissingProjectKeysAreNotZeroOrGlobalServiceNames() {
        assertNull(serviceMemory("18446744073709551615"))
        assertNull(serviceMemory("-1"))
        assertEquals("12 MiB", serviceMemory((12 * 1024 * 1024).toString()))
        assertNull(projectUnit(null))
        assertNull(projectUnit("a".repeat(31) + "/"))
        assertEquals("server-launcher-" + "b".repeat(32) + ".service", projectUnit("b".repeat(32)))
    }
}
