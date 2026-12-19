package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class ServiceLinksTest {
    private val parent = "app.service"
    private val source = "Id=$parent\nLoadState=loaded\nRequires=\nWants=\nRequiredBy=\nWantedBy=\n" +
        "Before=\nAfter=\nConflicts=\nPartOf=\nBindsTo=\n"
    private val target = "worker@blue.service"

    @Test fun distinguishesRequiresReverseAndOrderingAndIncludesTheRealRootMount() {
        val raw = source.replace("Requires=\n", "Requires=$target -.mount -.slice\n")
            .replace("RequiredBy=\n", "RequiredBy=dependent.service\n")
            .replace("After=\n", "After=network.target\n")
        val report = directUnitLinks(raw, parent)!!
        assertTrue(report.canonical)
        assertEquals(listOf(
            UnitLink("Requires", target), UnitLink("Requires", "-.mount"), UnitLink("Requires", "-.slice"),
            UnitLink("RequiredBy", "dependent.service"), UnitLink("After", "network.target"),
        ), report.links)
        for (supported in listOf(target, "-.mount", "var-log.mount", "network.target", "logger.socket"))
            assertTrue(supported, canReadUnitLink(parent, supported))
        for (inert in listOf(parent, ".service", "*.service", "-x.service", "../x.service", "tool@.service",
            "alias\u202e.service", "tool@.target", "/run/network.target", "-other.mount",
            "job.timer", "-.slice", "-.automount", "x".repeat(248) + ".service"))
            assertFalse(inert, canReadUnitLink(parent, inert))
        assertFalse(directUnitLinks(source.replace(parent, "canonical.service"), parent)!!.canonical)
        assertFalse(directUnitLinks(source.replace("loaded", "not-found"), parent)!!.canonical)
    }

    @Test fun onlyCompleteExplicitlyEmptyRelationshipsProduceAnEmptyList() {
        assertTrue(directUnitLinks(source, parent)!!.links.isEmpty())
        assertNotNull(directUnitLinks(source.replace("Wants=\n", "Wants=" +
            (1..128).joinToString(" ") { "unit-${it}.service" } + "\n"), parent))
        for (bad in listOf("", "Requires=x.service\n", source.dropLast(1), "Id=$parent\n" + source,
            source.replace("Wants=\n", ""),
            source.replace("After=\n", "After=log.service  other.service\n"),
            source.replace("Wants=\n", "Wants=same.service same.service\n"),
            source.replace("After=\n", "After=unsafe*.service\n"),
            source + "Files=/not/links\n",
            source.replace("Wants=\n", "Wants=" +
                (1..129).joinToString(" ") { "unit-${it}.service" } + "\n")))
            assertNull(bad, directUnitLinks(bad, parent))
    }
}
