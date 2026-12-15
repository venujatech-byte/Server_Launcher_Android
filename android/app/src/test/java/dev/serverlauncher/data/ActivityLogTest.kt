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
}
