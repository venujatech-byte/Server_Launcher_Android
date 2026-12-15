package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.DockerAction
import uniffi.server_launcher_core.DockerPlan

class DockerChangeTest {
    @Test fun eachNativeOperationHasAnExplicitRoute() {
        val all = EnginePage.entries.flatMap { it.changes() }.toSet()
        assertEquals(EngineChange.entries.toSet(), all)
        assertEquals(DockerAction.entries.toSet(), all.mapNotNull { it.action }.toSet())
        assertEquals(DockerPlan.entries.toSet(), all.mapNotNull { it.plan }.toSet())
        assertTrue(EnginePage.Disk.changes().isEmpty())
    }

    @Test fun identityIsNotReplacedByAnEditedLabel() {
        val current = EngineLocation(EnginePage.Container, "abc123", "display-name")
        val input = EngineInput(EngineChange.Stop, current, first = "other-id")
        assertEquals("abc123", input.target)
        assertFalse(input.copy(ports = "1:2").ready)
        assertFalse(input.copy(operation = EngineChange.RemoveImage).ready)
        assertTrue(input.ready)
    }

    @Test fun requirePathAndProjectBeforeReadingCompose() {
        val input = EngineInput(EngineChange.Inspect, EngineLocation(EnginePage.Compose))
        assertFalse(input.ready)
        assertFalse(input.copy(first = "service.yml").ready)
        assertTrue(input.copy(first = "service.yml", second = "app").ready)
        assertTrue(EngineChange.Down.destructive)
        assertTrue(EngineChange.Down.compose)
    }
}
