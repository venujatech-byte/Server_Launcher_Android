package dev.serverlauncher.data

import dev.serverlauncher.R
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import uniffi.server_launcher_core.MonitorSource
import uniffi.server_launcher_core.PanelRow
import uniffi.server_launcher_core.RemotePanel

// The dashboard deliberately has two allowlists. A missing remote connection must
// never cause a read from the phone and label it with a remote workspace name.
internal enum class MonitorPage(
    val label: Int,
    val panel: RemotePanel? = null,
    val source: MonitorSource? = null,
) {
    Sensors(R.string.sensors, source = MonitorSource.HIGHLIGHTS),
    Top(R.string.monitor_top, RemotePanel.PROCESSES),
    Cpu(R.string.monitor_cpu, RemotePanel.CPU),
    Ram(R.string.memory, RemotePanel.MEMORY),
    Graphics(R.string.monitor_gpu, source = MonitorSource.GRAPHICS),
    Storage(R.string.monitor_storage, RemotePanel.STORAGE),
    Disk(R.string.monitor_disk_io, source = MonitorSource.DISK_COUNTERS),
    Wifi(R.string.monitor_wifi, source = MonitorSource.WIRELESS),
    Traffic(R.string.monitor_data, RemotePanel.NETWORK_IO),
    Power(R.string.monitor_power, RemotePanel.BATTERY),
    Bluetooth(R.string.monitor_bluetooth, source = MonitorSource.BLUETOOTH),
    Temperature(R.string.monitor_temp, RemotePanel.TEMPERATURES),
    Processes(R.string.monitor_processes, RemotePanel.PROCESSES),
    Journal(R.string.monitor_journal, RemotePanel.JOURNAL),
    Process(R.string.monitor_process, RemotePanel.PROCESS_DETAIL),
    Descriptors(R.string.monitor_files, source = MonitorSource.DESCRIPTORS),
    Maps(R.string.monitor_maps, source = MonitorSource.PROCESS_MEMORY),
    Io(R.string.monitor_io, source = MonitorSource.PROCESS_IO),
    WholeDisks(R.string.monitor_whole_disks, RemotePanel.WHOLE_DISKS);

    val processList get() = this == Top || this == Processes
    val processDetail get() = this in processPages

    companion object {
        val processPages = listOf(Process, Descriptors, Maps, Io)
        val phonePages = listOf(Cpu, Ram, Storage, Traffic, Power, Temperature)
        val hostPages = listOf(Top, Cpu, Ram, Graphics, Storage, Wifi, Traffic,
            Power, Bluetooth, Temperature, Processes, Journal)
    }
}

internal const val MAX_MONITOR_SAMPLES = 60
internal val monitorIntervals = listOf(0, 5, 10, 30)
internal fun monitorSampleLimit(seconds: Int) = if (seconds == 0) 1 else MAX_MONITOR_SAMPLES

// Process details are a snapshot, not a subscription to a potentially reused PID.
// The journal and whole-disk list likewise stay still while being inspected.
internal fun MonitorPage.canPoll() =
    !processDetail && this != MonitorPage.Journal && this != MonitorPage.WholeDisks

internal fun MonitorPage.target(pid: String?): String {
    if (!processDetail) return ""
    require(pid != null && pid.toIntOrNull()?.let { it > 0 && it.toString() == pid } == true)
    return pid
}

internal data class MonitorSnapshot(
    val rows: List<PanelRow>,
    val highlights: List<PanelRow> = emptyList(),
    val wholeDisksIncomplete: Boolean = false,
    val storageVolumes: List<StorageVolume> = emptyList(),
)

internal fun wholeDiskSnapshot(rows: List<PanelRow>): MonitorSnapshot {
    // The fixed Rust inventory reader adds this out-of-band row only for partial results.
    val (status, disks) = rows.partition { it.id == "whole-disks:partial" }
    return MonitorSnapshot(disks, wholeDisksIncomplete = status.isNotEmpty())
}

internal fun monitorPercent(taken: Long, total: Long): Int? =
    if (total > 0 && taken in 0..total) (taken.toDouble() * 100 / total).toInt() else null

internal fun monitorCharge(level: Int, scale: Int): Int? = monitorPercent(level.toLong(), scale.toLong())

internal fun PanelRow.usagePercent(): Float? =
    subtitle.takeIf { it.endsWith('%') }?.dropLast(1)?.toFloatOrNull()?.takeIf { it in 0f..100f }

internal data class MonitorLine(val key: String, val points: List<Float> = emptyList()) {
    fun append(reading: PanelRow): MonitorLine {
        val value = if (reading.id == "cpu" || reading.id == "ram") reading.usagePercent()
            else reading.subtitle.removeSuffix("%").removeSuffix(" °C").toFloatOrNull()
        if (value == null || !value.isFinite()) return MonitorLine(reading.id)
        val history = if (key == reading.id) points.takeLast(MAX_MONITOR_SAMPLES - 1) else emptyList()
        return MonitorLine(reading.id, history + value)
    }
}

internal enum class MonitorSort { Cpu, Memory, Pid }

private fun PanelRow.percent(order: MonitorSort): Float {
    val raw = if (order == MonitorSort.Memory) detail.substringAfter(" · ").substringBefore("%")
        else state.substringBefore("%")
    return raw.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f } ?: -1f
}

internal fun filterMonitor(
    page: MonitorPage,
    rows: List<PanelRow>,
    input: String,
    sort: MonitorSort,
    errorsOnly: Boolean,
): List<PanelRow> {
    val query = input.trim()
    val alerts = errorsOnly && page == MonitorPage.Journal
    val matching = if (query.isEmpty() && !alerts) rows else rows.filter {
        (!alerts || it.state == "Error" || it.state == "Warning") &&
            (query.isEmpty() || it.title.contains(query, true) || it.subtitle.contains(query, true) ||
                it.detail.contains(query, true) || it.state.contains(query, true))
    }
    if (!page.processList || matching.size < 2) return matching
    // Parse the PID and usage once. Sorting boxed numbers or parsing on
    // every comparison is costly when a host has thousands of processes.
    class Rank(val row: PanelRow) {
        val pid = row.id.toIntOrNull() ?: Int.MAX_VALUE
        val usage = if (sort == MonitorSort.Pid) 0f else row.percent(sort)
    }
    val ranks = matching.mapTo(ArrayList(matching.size), ::Rank)
    ranks.sortWith { a, b ->
        val order = b.usage.compareTo(a.usage)
        if (order == 0) a.pid.compareTo(b.pid) else order
    }
    return ranks.map { it.row }
}

// Fetch serially. The interval starts after completion, not while another SSH
// request is in flight. The caller cancels the coroutine on cover/pause/exit.
internal suspend fun collectMonitor(
    page: MonitorPage,
    seconds: Int,
    read: suspend () -> MonitorSnapshot,
    publish: (MonitorSnapshot) -> Unit,
    limit: Int = monitorSampleLimit(seconds),
    wait: suspend (Long) -> Unit = { delay(it) },
) {
    require(seconds in monitorIntervals && (seconds == 0 || page.canPoll()))
    require(limit in 1..monitorSampleLimit(seconds))
    repeat(limit) { index ->
        if (index > 0) wait(seconds * 1_000L)
        currentCoroutineContext().ensureActive()
        val snapshot = read()
        currentCoroutineContext().ensureActive()
        publish(snapshot)
        if (snapshot.highlights.isEmpty() && snapshot.rows.isEmpty()) return
    }
}
