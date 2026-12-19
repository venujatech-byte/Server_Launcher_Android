package dev.serverlauncher.data

import dev.serverlauncher.data.DockerBuildRecheck.Completion.*
import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.PanelRow

class DockerBuildRecheckTest {
    @Test fun checkedImageDetailsNeverUseATagOrDifferentOrAmbiguousIdentity() {
        val id = "sha256:" + "c".repeat(64)
        val other = "sha256:" + "d".repeat(64)
        fun row(name: String, value: String) = PanelRow(name, name, value, "", "")
        val size = row("Size", "1048576")
        val rows = listOf(row("Id", id), size, row("Env", "not an image detail"))
        assertEquals(listOf(size), checkedBuildImageDetails(id, rows))
        assertNull(checkedBuildImageDetails(other, rows))
        assertNull(checkedBuildImageDetails(id, rows + row("Id", other)))
        assertNull(checkedBuildImageDetails(id, rows.filterNot { it.id == "Size" }))
        assertNull(checkedBuildImageDetails(id, rows + row("Size", "7")))
        for (invalid in listOf("sha256:1234", "demo:next", "sha256:" + "C".repeat(64), "$id\n"))
            assertFalse(isCheckedImageId(invalid))
    }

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
