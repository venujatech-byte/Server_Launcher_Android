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
    Io(R.string.monitor_io, source = MonitorSource.PROCESS_IO);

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

// Process details are a snapshot, not a subscription to a potentially reused PID.
// The journal likewise remains still while a person is searching or reading it.
internal fun MonitorPage.canPoll() = !processDetail && this != MonitorPage.Journal

internal fun MonitorPage.target(pid: String?): String {
    if (!processDetail) return ""
    require(pid != null && pid.toIntOrNull()?.let { it > 0 && it.toString() == pid } == true)
    return pid
}

internal data class MonitorSnapshot(
    val rows: List<PanelRow>,
    val highlights: List<PanelRow> = emptyList(),
)

internal fun monitorPercent(taken: Long, total: Long): Int? =
    if (total > 0 && taken in 0..total) (taken.toDouble() * 100 / total).toInt() else null

internal fun monitorCharge(level: Int, scale: Int): Int? = monitorPercent(level.toLong(), scale.toLong())

internal data class MonitorLine(val key: String, val points: List<Float> = emptyList()) {
    fun append(reading: PanelRow): MonitorLine {
        val value = reading.subtitle.removeSuffix("%").removeSuffix(" °C").toFloatOrNull()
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
    val matching = rows.filter {
        (!errorsOnly || page != MonitorPage.Journal || it.state == "Error" || it.state == "Warning") &&
            (query.isEmpty() || it.title.contains(query, true) || it.subtitle.contains(query, true) ||
                it.detail.contains(query, true) || it.state.contains(query, true))
    }
    if (!page.processList) return matching
    val byPid = compareBy<PanelRow> { it.id.toIntOrNull() ?: Int.MAX_VALUE }
    // Extract numeric keys once per row, not on each comparison during sorting.
    return if (sort == MonitorSort.Pid) matching.sortedWith(byPid)
        else matching.map { it to it.percent(sort) }
            .sortedWith(compareByDescending<Pair<PanelRow, Float>> { it.second }
                .thenBy { it.first.id.toIntOrNull() })
            .map { it.first }
}

// Fetch serially. The interval starts after completion, not while another SSH
// request is in flight. The caller cancels the coroutine on cover/pause/exit.
internal suspend fun collectMonitor(
    page: MonitorPage,
    seconds: Int,
    read: suspend () -> MonitorSnapshot,
    publish: (MonitorSnapshot) -> Unit,
    wait: suspend (Long) -> Unit = { delay(it) },
) {
    require(seconds in monitorIntervals && (seconds == 0 || page.canPoll()))
    val count = if (seconds == 0) 1 else MAX_MONITOR_SAMPLES
    repeat(count) { index ->
        if (index > 0) wait(seconds * 1_000L)
        currentCoroutineContext().ensureActive()
        val snapshot = read()
        currentCoroutineContext().ensureActive()
        publish(snapshot)
        if (snapshot.highlights.isEmpty() && snapshot.rows.isEmpty()) return
    }
}

// A single journal record can contain many lines. Keep text layout bounded even
// at large font scales and never split a surrogate pair across selectable blocks.
internal fun monitorChunks(text: String): List<String> = buildList {
    var start = 0
    while (start < text.length) {
        var end = minOf(start + 512, text.length)
        if (end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
        add(text.substring(start, end))
        start = end
    }
}
