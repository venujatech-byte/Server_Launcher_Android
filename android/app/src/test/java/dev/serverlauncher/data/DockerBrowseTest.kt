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

    @Test fun attachmentViewUsesOnlyTheSelectedFullNetworkIdAndHasNoActions() {
        val net = checkNotNull(EngineLocation(EnginePage.Networks).child(row))
        val entry = checkNotNull(net.attachments())
        assertEquals(EnginePage.NetworkAttachments,entry.page)
        assertEquals(row.id,entry.id)
        assertEquals(row.title,entry.label)
        assertEquals("",entry.project)
        assertTrue(entry.page.changes().isEmpty())
        assertNull(entry.child(row))
        assertNull(entry.attachments())
        assertNull(net.copy(id = row.id.take(12)).attachments())
        assertNull(net.copy(id = row.id.uppercase()).attachments())
        assertNull(net.copy(project = "other").attachments())
        assertNull(net.copy(page = EnginePage.Image).attachments())
    }

    @Test fun localImageMetadataRequiresAnImmutableImageAndHasNoActionRoute() {
        val id = "sha256:" + "b".repeat(64)
        val image = EngineLocation(EnginePage.Image,id,"frontend:dev")
        val meta = checkNotNull(image.imageMetadata())
        assertEquals(EnginePage.ImageMetadata,meta.page)
        assertEquals(id,meta.id)
        assertEquals("frontend:dev",meta.label)
        assertNull(image.copy(id = "frontend:dev").imageMetadata())
        assertNull(image.copy(id = id.take(19)).imageMetadata())
        assertNull(image.copy(id = id.replace('b','B')).imageMetadata())
        assertNull(image.copy(project = "different").imageMetadata())
        assertNull(image.copy(page = EnginePage.Layers).imageMetadata())
        assertNull(meta.imageMetadata())
        assertTrue(meta.page.changes().isEmpty())
    }
}
