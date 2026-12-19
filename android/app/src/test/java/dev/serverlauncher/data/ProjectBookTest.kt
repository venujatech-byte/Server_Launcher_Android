package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class ProjectBookTest {
    private val first = "a".repeat(32)
    private val second = "b".repeat(32)
    private val link = ProjectLink("Docs", "https://docs.example.org:8443/releases/v1.2/")

    @Test fun explicitHttpsHandoffRejectsCredentialsCallbacksAndAmbiguousHosts() {
        assertTrue(projectLinkAllowed(link.url))
        assertTrue(projectLinkAllowed("https://docs.example.org"))
        listOf("http://docs.example.org", "https://name:pass@example.org", "https://user@example.org",
            "https://example.org:99999", "https://example.org:0", "https://example.org:",
            "https://example.org?token=abc", "https://example.org/#abc", "https://example.org//elsewhere",
            "https://example.org/../admin", "https://example.org/%2E%2E", "https://example.org/ä",
            "https://localhost", "https://a.localhost", "https://127.0.0.1", "https://[::1]",
            "https://xn--example.org", "https://example.org\\@example.net", "https://example.org/a\nb",
            "intent://example.org", "//example.org").forEach { assertFalse(it, projectLinkAllowed(it)) }
    }

    @Test fun editsPreserveOtherEntriesAndOnlyEmptyNotebookIsRemoved() {
        val existing = ProjectOptions(listOf(link))
        val raw = ProjectBook.decode(null).replacement(first, existing)
        val one = ProjectBook.decode(raw)
        assertEquals(raw, one.original)
        assertEquals(existing, one.entries[first])
        val next = ProjectOptions(policy = StartPolicy(true, 5, 30), observePort = true)
        val two = ProjectBook.decode(one.replacement(second, next))
        assertEquals(mapOf(first to existing, second to next), two.entries)
        val remaining = ProjectBook.decode(two.replacement(first, ProjectOptions()))
        assertEquals(mapOf(second to next), remaining.entries)
        assertNull(remaining.replacement(second, ProjectOptions()))
    }

    @Test fun editingOnlyLinksPreservesOptionsAndRejectsDuplicates() {
        val existing = ProjectOptions(listOf(link), StartPolicy(true, 5, 30), true, "Demos")
        val docs = ProjectLink("Guide", "https://docs.example.net/manual")
        assertEquals(existing, existing.copy(links = listOf(docs)).copy(links = existing.links))
        assertThrows(IllegalArgumentException::class.java) { existing.copy(links = listOf(docs, docs)) }
        assertThrows(IllegalArgumentException::class.java) { existing.copy(links = (1..9).map {
            ProjectLink("Guide", "https://docs.example.net/manual/$it")
        }) }
    }

    @Test fun linkEditsRoundTripAndOnlyAffectTheSelectedProject() {
        val baseline = ProjectOptions(policy = StartPolicy(true, 5, 30), observePort = true, group = "Demos")
        val book = ProjectBook.decode(ProjectBook.decode(null).replacement(first, baseline))
        val existing = ProjectOptions(listOf(link), group = "Shared")
        val two = ProjectBook.decode(book.replacement(second, existing))
        val docs = ProjectLink("Guide", "https://docs.example.net/manual")
        val edited = ProjectBook.decode(two.replacement(first, baseline.copy(links = listOf(docs))))
        assertEquals(baseline.copy(links = listOf(docs)), edited.entries[first])
        assertEquals(existing, edited.entries[second])
        val removed = ProjectBook.decode(edited.replacement(first, baseline))
        assertEquals(two.entries, removed.entries)
    }

    @Test fun listenerFollowUpIsOptInLimitedAndStopsAsSoonAsThePortAppears() {
        assertFalse(ProjectOptions().observePort)
        val wait = ListenerWindow(8080, 500)
        repeat(4) { assertTrue(wait.retry(setOf(80), 500L + 2_000L * it)) }
        assertFalse(wait.retry(emptySet(), 8_500))
        val early = ListenerWindow(8080, 500)
        assertFalse(early.retry(setOf(8080), 501))
        assertFalse(early.retry(emptySet(), 503))
        assertFalse(ListenerWindow(8080, 500).retry(emptySet(), 8_501))
        assertFalse(ListenerWindow(8080, 500).retry(emptySet(), 498))
    }

    @Test fun groupsFollowStableIdsAndNeverTransferWhenAPortIsReused() {
        val book = ProjectBook.decode(ProjectBook.decode(null).replacement(first, ProjectOptions(group = "Workshop")))
        val groups = book.groups(mapOf(8080.toUShort() to second, 3000.toUShort() to first))
        assertEquals(mapOf(3000.toUShort() to "Workshop"), groups)
        assertTrue(portMatches(3000, "shop", groups.getValue(3000u)))
        assertTrue(book.groups(emptyMap()).isEmpty())
        assertNull(book.replacement(first, ProjectOptions()))
        listOf("  ", " team", "a\u202Eb", "a".repeat(101)).forEach { name ->
            assertThrows(IllegalArgumentException::class.java) { ProjectOptions(group = name) }
        }
    }

    @Test fun invalidPolicyOrForeignContentDoesNotBecomeAnEditableDefault() {
        listOf("[]", """{"bad":{}}""", """{"$first":{"other":1}}""",
            """{"$first":{"policy":{"restartOnFailure":true,"delay":0,"stopTimeout":4}}}""",
            """{"$first":{"links":[{"label":"Docs","url":"http://example.org"}]}}""").forEach { text ->
            assertThrows(IllegalArgumentException::class.java) { ProjectBook.decode(text) }
        }
        assertThrows(IllegalArgumentException::class.java) { StartPolicy(true, 61, 1) }
        assertThrows(IllegalArgumentException::class.java) { StartPolicy(false, 1, 121) }
        assertThrows(IllegalArgumentException::class.java) { ProjectOptions(listOf(link, link)) }
        assertThrows(IllegalArgumentException::class.java) { ProjectBook.decode(null).replacement("8080", ProjectOptions()) }
    }
}
