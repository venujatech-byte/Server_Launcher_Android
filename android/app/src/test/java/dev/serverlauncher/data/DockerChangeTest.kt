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

    @Test fun customLimitsAreAcceptedOnlyForNewContainers() {
        val defaults = ContainerLimits()
        assertEquals(0, defaults.options("").cpus.toInt())
        val limits = ContainerLimits("1", "512", true)
        val new = EngineInput(EngineChange.NewContainer, EngineLocation(EnginePage.Containers),
            "demo:stable", "app", "8080:80", limits)
        assertTrue(new.ready)
        assertEquals(512, limits.options(new.ports).memoryMib.toInt())
        assertTrue(limits.options(new.ports).restartUnlessStopped)
        for (bad in listOf("0", "63", "-512", "512m", "1048577", "1;2"))
            assertFalse(new.copy(resources = limits.copy(memory = bad)).ready)
        assertFalse(limits.copy(cpu = "257").valid)
        assertFalse(EngineInput(EngineChange.Pull, EngineLocation(EnginePage.Images),
            first = "demo:stable", resources = limits).ready)
    }

    @Test fun selectedImageCreateCannotSwitchToATagOrAnotherRoute() {
        val image = EngineLocation(EnginePage.Image, "sha256:" + "a".repeat(64), "mutable:latest")
        val create = EngineInput(EngineChange.NewContainerFromImage, image,
            first = "other:latest", second = "app", ports = "8080:80")
        assertTrue(create.ready)
        assertEquals(image.id, create.target)
        assertFalse(create.copy(second = "--privileged").ready)
        assertFalse(create.copy(location = image.copy(id = "mutable:latest")).ready)
        assertFalse(create.copy(location = image.copy(id = "sha256:" + "a".repeat(12))).ready)
        assertFalse(create.copy(location = image.copy(page = EnginePage.History)).ready)
        assertTrue(EngineChange.NewContainerFromImage in EnginePage.Image.changes())
    }

    @Test fun imageCreateNeedsExactlyOneAcknowledgedFullContainerId() {
        val id = "b".repeat(64)
        assertTrue(confirmedContainerCreate("$id\n", "", 0, false))
        for (unexpected in listOf(id, "${id.take(12)}\n", "$id\n$id\n", " $id\n", "$id\r\n"))
            assertFalse(confirmedContainerCreate(unexpected, "", 0, false))
        assertFalse(confirmedContainerCreate("$id\n", "unexpected", 0, false))
        assertFalse(confirmedContainerCreate("$id\n", "", 1, false))
        assertFalse(confirmedContainerCreate("$id\n", "", 0, true))
    }

    @Test fun identityIsNotReplacedByAnEditedLabel() {
        val current = EngineLocation(EnginePage.Container, "abc123", "display-name")
        val input = EngineInput(EngineChange.Stop, current, first = "other-id")
        assertEquals("abc123", input.target)
        assertFalse(input.copy(ports = "1:2").ready)
        assertFalse(input.copy(operation = EngineChange.RemoveImage).ready)
        assertTrue(input.ready)
    }

    @Test fun renameIsScopedToOneExactReviewedContainer() {
        val target = EngineLocation(EnginePage.Container, "a".repeat(64), "test", state = "running")
        val form = EngineInput(EngineChange.Rename, target, first = "not used", second = "front-end.2")
        assertTrue(form.ready)
        assertEquals(target.id, form.target)
        for (bad in listOf("", "-flag", "test", "multiple names", "part/other", "a".repeat(129)))
            assertFalse(form.copy(second = bad).ready)
        for (wrong in listOf(target.copy(id = "a".repeat(12)), target.copy(state = "dead"),
            target.copy(label = ""), target.copy(page = EnginePage.Image)))
            assertFalse(form.copy(location = wrong).ready)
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
