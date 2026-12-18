package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class ServiceFieldsTest {
    @Test fun managedServiceMustMatchDescriptionIdAndTransientFlag() {
        val id = "c".repeat(32)
        val status = mapOf("Description" to "Server Launcher $id", "Id" to "server-launcher-$id.service",
            "Transient" to "yes", "LoadState" to "loaded")
        assertTrue(matchesProject(id, status))
        status.keys.forEach { assertFalse(matchesProject(id, status - it)) }
        assertFalse(matchesProject(id, status + ("Transient" to "no")))
        assertFalse(matchesProject(id, status + ("Description" to "Manual")))
        assertFalse(matchesProject(id, status + ("Id" to "manual.service")))
        assertFalse(matchesProject(null, status))
    }

    @Test fun totalCpuTimeIsNeverShownAsUtilisation() {
        assertNull(serviceCpu("18446744073709551615"))
        assertNull(serviceCpu("-1"))
        assertEquals("<1 ms", serviceCpu("1"))
        assertEquals("300 ms", serviceCpu("300000000"))
        assertEquals("59 s", serviceCpu("59000000000"))
        assertEquals("1m 20s", serviceCpu("80000000000"))
        assertEquals("2h 5m", serviceCpu("7500000000000"))
    }

    @Test fun filteredSnapshotContainsOnlyMatchingLinesAndPreservesEmptySearch() {
        val raw = "alpha\r\nError 503\r\nwarm\nERROR 503\n"
        assertSame(raw, filterOutput(raw, "   "))
        assertEquals("Error 503\nERROR 503", filterOutput(raw, " error "))
        assertEquals("", filterOutput(raw, "404"))
        val longLine = "a".repeat(1022) + "[XYZ] alpha"
        assertEquals(longLine, filterOutput("xyz\n$longLine\nz", "[xyz]"))
    }

    @Test fun parseExactStatusAndNeverTreatTransitionAsInactive() {
        val fields = serviceFields("Description=job=sync\nMainPID=31\nMainPID=44\nAfter=\nIgnore this\n")
        assertEquals(mapOf("Description" to "job=sync", "MainPID" to "31"), fields)
        assertNull(serviceState("activating","start"))
        assertNull(serviceState("active","exited"))
        assertEquals(ServiceState.Running,serviceState("active","running"))
        assertEquals(ServiceState.Failed,serviceState("failed","failed"))
        assertEquals(ServiceState.Stopped,serviceState("inactive","dead"))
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
