package dev.serverlauncher.data

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.MonitorSource
import uniffi.server_launcher_core.NoHandle
import uniffi.server_launcher_core.PanelRow
import uniffi.server_launcher_core.RemotePanel
import uniffi.server_launcher_core.Session

class MonitorModelTest {
    private fun process(id: Int, name: String, cpu: String, memory: String) =
        PanelRow(id.toString(), name, "PID $id · test", "8 MiB resident · $memory% memory · S", "$cpu% CPU")
    private val processes = listOf(process(101, "worker", "2.5", "12.1"),
        process(9, "shell", "205.5", "0.2"), process(42, "compiler", "18.2", "6.0"))

    @Test fun metricsAreNumericAndSearchIncludesPidAndWarnings() {
        fun filtered(sort: MonitorSort, query: String = "") =
            filterMonitor(MonitorPage.Processes, processes, query, sort, false).map { it.id }
        assertEquals(listOf("9", "42", "101"), filtered(MonitorSort.Cpu))
        assertEquals(listOf("101", "42", "9"), filtered(MonitorSort.Memory))
        assertEquals(listOf("9", "42", "101"), filtered(MonitorSort.Pid))
        assertEquals(listOf("42"), filtered(MonitorSort.Cpu, "PId 42"))
        assertEquals(listOf("101"), filtered(MonitorSort.Memory, " WoRK "))
        val journal = listOf("Warning", "Error", "Info").map { PanelRow(it, "Message", "host", "12:24", it) }
        assertEquals(listOf("Warning", "Error"),
            filterMonitor(MonitorPage.Journal, journal, "", MonitorSort.Cpu, true).map { it.state })
        assertEquals(listOf("Info"),
            filterMonitor(MonitorPage.Journal, journal, "info", MonitorSort.Cpu, false).map { it.state })
    }

    @Test fun equalLoadResolvesByNumericPidAndUnfilteredJournalReusesInput() {
        val tied = listOf(process(102, "a", "2", "0.1"), process(7, "b", "2", "0.1"))
        for (sort in MonitorSort.entries) {
            val visible = filterMonitor(MonitorPage.Top, tied, "", sort, false)
            assertEquals(listOf("7", "102"), visible.map { it.id })
        }
        assertSame(tied, filterMonitor(MonitorPage.Journal, tied, " ", MonitorSort.Cpu, false))
    }

    @Test fun topReadsOnlyProcessRowsWhileDedicatedCpuStillGetsAMeasuredSample() = runBlocking {
        val calls = mutableListOf<RemotePanel>()
        var highlights = 0
        val cpu = PanelRow("cpu","CPU","24.0%","1 second sample","")
        val inventory = PanelRow("Architecture","Architecture","x86_64","","")
        val peer = object : Session(NoHandle) {
            override fun connected() = true
            override suspend fun panel(panel: RemotePanel, target: String): List<PanelRow> {
                assertEquals("",target)
                calls += panel
                return when (panel) {
                    RemotePanel.PROCESSES -> processes
                    RemotePanel.CPU -> listOf(inventory)
                    else -> error("Unexpected monitor panel")
                }
            }
            override suspend fun monitor(source: MonitorSource, target: String): List<PanelRow> {
                assertEquals(MonitorSource.HIGHLIGHTS,source)
                assertEquals("",target)
                highlights++
                return listOf(cpu,PanelRow("ram","Memory","39.0%","",""))
            }
        }
        assertEquals(MonitorSnapshot(processes),readRemoteMonitor(peer,MonitorPage.Top,null))
        assertEquals(0,highlights)
        assertEquals(MonitorSnapshot(listOf(inventory),listOf(cpu)),readRemoteMonitor(peer,MonitorPage.Cpu,null))
        assertEquals(listOf(RemotePanel.PROCESSES,RemotePanel.CPU),calls)
        assertEquals(1,highlights)
    }

    @Test fun ramUsesOneSnapshotAndRejectsRetiredSessions() = runBlocking {
        val detail = PanelRow("MemTotal", "Total RAM", "2.0 GiB", "", "")
        val chart = PanelRow("ram", "Memory", "75.0%", "1.5 GiB / 2.0 GiB", "")
        var calls = 0
        var active = true
        val session = object : Session(NoHandle) {
            override fun connected() = active
            override suspend fun panel(panel: RemotePanel, target: String): List<PanelRow> {
                assertEquals(RemotePanel.MEMORY, panel)
                assertEquals("", target)
                calls++
                if (calls == 3) active = false
                return if (calls == 1) listOf(detail, chart) else listOf(detail)
            }
        }
        suspend fun snapshot() = readRemoteMonitor(session, MonitorPage.Ram, null)
        assertEquals(MonitorSnapshot(listOf(detail), listOf(chart)), snapshot())
        assertEquals(MonitorSnapshot(listOf(detail)), snapshot())
        assertEquals(2, calls)
        try {
            snapshot()
            fail("stale snapshot")
        } catch (_: IllegalStateException) { }
    }

    @Test fun unavailablePhoneMetricsNeverProduceBogusPercentages() {
        assertNull(monitorCharge(-1, 100))
        assertNull(monitorCharge(30, 0))
        assertNull(monitorCharge(101, 100))
        assertEquals(50, monitorCharge(10, 20))
        assertEquals(0, monitorCharge(0, 100))
        assertEquals(100, monitorPercent(Long.MAX_VALUE, Long.MAX_VALUE))
        assertNull(monitorPercent(10L, -1L))
    }

    @Test fun eachRemotePageMapsToOneSourceAndPhoneNeverExposesProcessOrJournalData() {
        MonitorPage.entries.forEach { page ->
            assertTrue((page.source != null) xor (page.panel != null))
            assertEquals(if (page.processDetail) "42" else "", page.target("42"))
            if (page.processDetail) {
                assertFalse(page.canPoll())
                listOf(null, "", "0", "01", "-2", "1/2", "3;test").forEach {
                    assertThrows(IllegalArgumentException::class.java) { page.target(it) }
                }
            }
        }
        assertFalse(MonitorPage.Journal.canPoll())
        assertFalse(MonitorPage.WholeDisks.canPoll())
        assertFalse(MonitorPage.WholeDisks in MonitorPage.phonePages)
        assertFalse(MonitorPage.WholeDisks in MonitorPage.hostPages)
        assertTrue(MonitorPage.phonePages.none {
            it.processDetail || it.processList || it == MonitorPage.Journal
        })
    }

    @Test fun trendsAreBoundedAndNeverJoinDifferentSensors() {
        fun reading(id: String, text: String) = PanelRow(id, id, text, "", "")
        var line = MonitorLine("")
        repeat(100) { line = line.append(reading("cpu", "$it%")) }
        assertEquals(MAX_MONITOR_SAMPLES, line.points.size)
        assertEquals(99f, line.points.last())
        assertTrue(line.append(reading("cpu", "NaN")).points.isEmpty())
        assertEquals(listOf(-2.3f), line.append(reading("temp", "-2.3 °C")).points)
    }

    @Test fun cpuAndRamTrendsOnlyContainInRangePercentageSamples() {
        fun reading(id: String,value: String) = PanelRow(id,id,value,"","")
        val cpu = MonitorLine("").append(reading("cpu","0.0%")).append(reading("cpu","100.0%"))
        assertEquals(listOf(0f,100f),cpu.points)
        for (invalid in listOf("NaN%","Infinity%","-1%","100.1%","39","")) {
            assertNull(reading("cpu",invalid).usagePercent())
            assertTrue(cpu.append(reading("cpu",invalid)).points.isEmpty())
        }
        val ram = cpu.append(reading("ram","39.1%"))
        assertEquals("ram",ram.key)
        assertEquals(listOf(39.1f),ram.points)
    }

    @Test fun refreshIsOptInSerialFiniteAndFailsClosed() = runBlocking {
        val snapshot = MonitorSnapshot(processes)
        var reads = 0
        var published = 0
        var waits = 0
        collectMonitor(MonitorPage.Top, 0, { reads++; snapshot }, { published++ }) { fail("manual wait") }
        assertEquals(1, published)
        collectMonitor(MonitorPage.Top, 5, {
            assertEquals(published, reads)
            reads++
            snapshot
        }, { published++ }) {
            assertEquals(5_000L, it)
            assertEquals(reads, published)
            waits++
        }
        assertEquals(MAX_MONITOR_SAMPLES + 1, reads)
        assertEquals(MAX_MONITOR_SAMPLES - 1, waits)
        collectMonitor(MonitorPage.Power, 10, { MonitorSnapshot(emptyList()) }, {}) {
            fail("empty sensor must stop")
        }
        for ((page, seconds) in listOf(MonitorPage.Process to 5, MonitorPage.Sensors to 1)) {
            try {
                collectMonitor(page, seconds, { fail("unsafe read"); snapshot }, {})
                fail("unsupported poll")
            } catch (_: IllegalArgumentException) { }
        }
        var count = 0
        try {
            collectMonitor(MonitorPage.Ram, 5, { count++; error("read failed") }, {}) {
                fail("failed read must stop")
            }
            fail("error lost")
        } catch (_: IllegalStateException) { }
        assertEquals(1, count)
    }

    @Test fun remainingBudgetResamplesImmediatelyThenUsesTheSelectedInterval() = runBlocking {
        val events = mutableListOf<String>()
        collectMonitor(MonitorPage.Top,30,{
            events += "read"
            MonitorSnapshot(processes)
        },{ events += "publish" },limit = 2) { wait -> events += "wait $wait" }
        assertEquals(listOf("read","publish","wait 30000","read","publish"),events)

        for ((seconds,limit) in listOf(0 to 2,5 to 0,10 to MAX_MONITOR_SAMPLES + 1)) {
            try {
                collectMonitor(MonitorPage.Sensors,seconds,{ error("invalid budget read") },{ fail("unexpected publish") },
                    limit = limit)
                fail("accepted invalid sampling budget")
            } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun cancelledReadsCannotPublishTheirSnapshot() = runBlocking {
        var delivered = false
        val job = launch {
            collectMonitor(MonitorPage.Sensors, 0, { cancel(); MonitorSnapshot(processes) },
                { delivered = true })
        }
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(delivered)
    }

    @Test fun largeJournalMessageRemainsWholeAndReadable() {
        val original = "a".repeat(1023) + "\uD83D\uDE80" + "\n".repeat(4096)
        val pieces = outputChunks(original)
        assertEquals(original, pieces.joinToString(""))
        assertTrue(pieces.all { it.length <= 1025 && !it.last().isHighSurrogate() })
        assertTrue(outputChunks("").isEmpty())
    }

    @Test fun partialWholeDiskStatusNeverBecomesACapacityOrReadingRow() {
        val device = PanelRow("vda", "vda", "1.0 MiB", "Virtual disk", "")
        val status = PanelRow("whole-disks:partial", "", "", "", "")
        assertEquals(listOf(device), wholeDiskSnapshot(listOf(device, status)).rows)
        assertTrue(wholeDiskSnapshot(listOf(device, status)).wholeDisksIncomplete)
        assertFalse(wholeDiskSnapshot(emptyList()).wholeDisksIncomplete)
        assertTrue(wholeDiskSnapshot(emptyList()).rows.isEmpty())
    }
}
