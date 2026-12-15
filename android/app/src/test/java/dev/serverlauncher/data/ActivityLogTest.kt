package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class ActivityLogTest {
    private val event = ActivityEvent(1000, ActivityKind.Connection, ActivityResultCode.Success)

    @Test fun optedOutDoesNotWriteAndEnablingRetentionIsNotRetroactive() {
        var raw: String? = null
        val writer = LogWriter({ raw }, { _, previous, next ->
            assertEquals(raw, previous)
            raw = next
        })
        writer.open("a")
        assertTrue(writer.update("a") { it.append(event) })
        assertNull(raw)
        writer.update("a") { it.configure(it.options.copy(retain = true)) }
        assertTrue(Journal.load(raw).events.isEmpty())
        writer.update("a") { it.append(event.copy(time = 2000)) }
        assertEquals(2000L, Journal.load(raw).events.single().time)
        writer.update("a") { it.configure(it.options.copy(retain = false)) }
        assertNull(raw)
        writer.close("a")
        assertTrue(writer.state.value.journal.events.isEmpty())
    }

    @Test fun pausedAndIgnoredSourcesCannotAppend() {
        val config = LogOptions(retain = true, sources = setOf(ActivityKind.Connection))
        val base = Journal(config)
        assertSame(base, base.append(event.copy(kind = ActivityKind.Script)))
        assertEquals(listOf(event), base.append(event).events)
        assertTrue(base.configure(config.copy(enabled = false)).append(event).events.isEmpty())
    }

    @Test fun failedWritesStopUntilReloadAndNeverChangeWorkspace() {
        var saves = 0
        val store = LogWriter({ Journal(LogOptions(retain = true)).persisted() },
            { _, _, _ -> saves++; error("changed") })
        store.open("a")
        assertFalse(store.update("b") { it.append(event) })
        assertTrue(!store.update("a") { it.append(event) } && store.state.value.failed)
        assertFalse(store.update("a") { it.append(event) })
        assertEquals(1, saves)
        assertTrue(store.state.value.journal.events.isEmpty())
        store.open("b")
        store.close("a")
        assertEquals("b", store.state.value.workspace)
    }

    @Test fun capAndExportNeverIncludeHostOrSourcePayloads() {
        val base = Journal(LogOptions(retain = true, limit = 100))
        val final = (1..104).fold(base) { acc, i -> acc.append(event.copy(time = i.toLong())) }
        assertEquals(100, final.events.size)
        assertEquals(5L, final.events.first().time)
        assertEquals(final, Journal.load(final.persisted()))
        assertEquals("Time (UTC)\tSource\tResult\n1970-01-01T00:00:01Z\tConnection\tSuccess\n",
            listOf(event).report())
        val worst = Journal(LogOptions(retain = true, limit = 1500),
            List(1500) { event.copy(time = Long.MAX_VALUE, result = ActivityResultCode.Cancelled) })
        assertTrue(checkNotNull(worst.persisted()).toByteArray().size < 256 * 1024)
    }

    @Test fun corruptionDoesNotFallBackToAnEmptyWritableLog() {
        val writer = LogWriter({ "{not-json" }, { _, _, _ -> fail("never overwrite") })
        writer.open("a")
        assertTrue(writer.state.value.failed)
        assertFalse(writer.update("a") { it.append(event) })
    }

    @Test fun burstsShareOneBoundedSaveAndReportOverflow() = kotlinx.coroutines.runBlocking {
        var saves = 0
        var raw = Journal(LogOptions(retain = true, limit = 100)).persisted()
        val writer = LogWriter({ raw }, { _, old, data -> assertEquals(raw, old); raw = data; saves++ })
        val inbox = LogInbox(writer)
        writer.open("a")
        repeat(150) { inbox.record("a", event.copy(time = it.toLong())) }
        inbox.processNext()
        assertEquals(1, saves)
        assertEquals((28L..127L).toList(), Journal.load(raw).events.map { it.time })
        inbox.processNext()
        assertTrue(writer.state.value.dropped)
        inbox.record("a", event)
        inbox.processNext()
        assertEquals(2, saves)
        assertEquals(event, writer.state.value.journal.events.last())
    }

    @Test fun controlsAndWorkspaceChangesSeparateBatches() = kotlinx.coroutines.runBlocking {
        val saved = mutableListOf<String>()
        val writer = LogWriter({ Journal(LogOptions(retain = true)).persisted() },
            { workspace, _, _ -> saved.add(workspace) })
        val inbox = LogInbox(writer)
        writer.open("a")
        inbox.record("a", event)
        inbox.control {
            assertEquals(listOf(event), writer.state.value.journal.events)
            writer.update("a") { it.copy(events = emptyList()) }
        }
        inbox.record("a", event.copy(time = 2000))
        inbox.control { writer.close("a"); writer.open("b") }
        inbox.record("a", event)
        inbox.record("b", event.copy(time = 3000))
        repeat(6) { inbox.processNext() }
        assertEquals(listOf("a", "a", "a", "b"), saved)
        assertEquals(listOf(event.copy(time = 3000)), writer.state.value.journal.events)
    }

    @Test fun filteringAndRetentionNeverMixOnAControlBoundary() = kotlinx.coroutines.runBlocking {
        var raw: String? = null
        val writer = LogWriter({ raw }, { _, _, data -> raw = data })
        val inbox = LogInbox(writer)
        writer.open("a")
        repeat(5) { inbox.record("a", event) }
        inbox.control {
            assertNull(raw)
            writer.update("a") {
                it.configure(LogOptions(retain = true, sources = setOf(ActivityKind.Project)))
            }
        }
        inbox.record("a", event)
        inbox.record("a", event.copy(kind = ActivityKind.Project))
        repeat(3) { inbox.processNext() }
        assertEquals(listOf(event.copy(kind = ActivityKind.Project)), Journal.load(raw).events)
    }
}
