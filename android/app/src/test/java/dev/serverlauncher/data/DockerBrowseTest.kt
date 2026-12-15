package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.PanelRow

class DockerBrowseTest {
    private val row = PanelRow("a".repeat(64), "api", "nginx", "Up 1 day", "running")

    @Test fun keepsFullIdsAndDoesNotRunDiscoveredComposeFiles() {
        val container = EngineLocation(EnginePage.Containers).child(row)!!
        assertEquals(EnginePage.Container, container.page)
        assertEquals(row.id, container.id)
        assertNull(EngineLocation(EnginePage.Compose).child(row.copy(detail = "/srv/compose.yml")))
        assertNull(EngineLocation(EnginePage.Disk).child(row))
    }

    @Test fun searchIncludesMetadataButNeverPromotesStdoutToStderr() {
        val error = row.copy(title = "output", state = "stderr")
        val rows = listOf(row, error)
        assertEquals(rows, matchingRows(rows, " NGINX ", false))
        assertEquals(listOf(error), matchingRows(rows, "", true))
        assertTrue(matchingRows(rows, "running", true).isEmpty())
        assertEquals(2, matchingRows(rows, row.id, false).size)
    }
}
