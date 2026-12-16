package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class ServiceLinksTest {
    private val parent = "app.service"
    private val source = "Id=$parent\nLoadState=loaded\n"
    private val target = "worker@blue.service"
    private val status = "Id=$target\nLoadState=loaded\nActiveState=active\nSubState=running\n"

    @Test fun directRelationshipsUseExactIdsAndDoNotMakeOtherKindsExecutable() {
        val report = directUnitLinks(source +
            "Requires=$target sockets.target tool@.service logger.socket\nAfter=$target\n", parent)!!
        assertTrue(report.canonical)
        assertEquals(listOf(UnitLink("Requires", target), UnitLink("Requires", "sockets.target"),
            UnitLink("Requires", "tool@.service"), UnitLink("Requires", "logger.socket"),
            UnitLink("After", target)), report.links)
        assertTrue(canReadUnitLink(parent, target))
        for (inert in listOf(parent, ".service", "*.service", "-x.service", "../x.service", "tool@.service",
            "alias\u202e.service", "name.target", "x".repeat(248) + ".service"))
            assertFalse(inert, canReadUnitLink(parent, inert))
        assertFalse(directUnitLinks(source.replace(parent, "canonical.service"), parent)!!.canonical)
        assertFalse(directUnitLinks(source.replace("loaded", "not-found"), parent)!!.canonical)
    }

    @Test fun missingMalformedDuplicateAndOversizeMetadataIsNotAnEmptyList() {
        assertTrue(directUnitLinks(source, parent)!!.links.isEmpty())
        assertNotNull(directUnitLinks(source + "Wants=" +
            (1..128).joinToString(" ") { "unit-${it}.service" } + "\n", parent))
        for (bad in listOf("", "Requires=x.service\n", source.dropLast(1), "Id=$parent\n" + source,
            source + "After=log.service  other.service\n", source + "Wants=same.service same.service\n",
            source + "After=unsafe*.service\n", source + "Files=/not/links\n",
            source + "Wants=" + (1..129).joinToString(" ") { "unit-${it}.service" } + "\n"))
            assertNull(bad, directUnitLinks(bad, parent))
    }

    @Test fun statusRequiresExactLoadedTargetAndSafeStateTokens() {
        assertEquals(LinkedServiceState("active", "running"),
            linkedServiceState("Description=not user-visible\n" + status, target))
        for (bad in listOf(status.replace(target, "replaced.service"), status.replace("loaded", "not-found"),
            status.replace("running", "../running"), status.replace("active\n", "unknown\n"),
            status + "ActiveState=failed\n", status.dropLast(1)))
            assertNull(bad, linkedServiceState(bad, target))
    }
}
