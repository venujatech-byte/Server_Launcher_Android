package dev.serverlauncher.data

import dev.serverlauncher.data.DockerBuildRecheck.Completion.*
import org.junit.Assert.*
import org.junit.Test

class DockerBuildRecheckTest {
    @Test fun onlyOneClickMayOwnTheCurrentRead() {
        val gate = DockerBuildRecheck()
        assertNull(gate.begin(false))
        val request = gate.begin(true)!!
        assertNull(gate.begin(true))
        assertEquals(Visible, gate.complete(request, true))
        assertEquals(Stale, gate.complete(request, true))
    }

    @Test fun aLateReadCannotPublishOrClearTheNextRead() {
        val gate = DockerBuildRecheck()
        val old = gate.begin(true)!!
        gate.retire()
        val current = gate.begin(true)!!
        assertEquals(Stale, gate.complete(old, true))
        assertNull(gate.begin(true))
        assertEquals(Visible, gate.complete(current, true))
    }

    @Test fun aForeignConnectionCannotPublishAnObservation() {
        val gate = DockerBuildRecheck()
        assertEquals(Retired, gate.complete(gate.begin(true)!!, false))
        assertNotNull(gate.begin(true))
    }
}
