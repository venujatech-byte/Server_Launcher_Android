package dev.serverlauncher.data

import uniffi.server_launcher_core.PanelRow

internal const val DISK_IO_SAMPLE_LIMIT = 24

internal data class DiskDevice(val name: String,val major: UInt,val minor: UInt)
internal data class DiskCountersAt(val centiseconds: ULong,val read: ULong,val written: ULong) {
    fun isNotBefore(other: DiskCountersAt) =
        centiseconds >= other.centiseconds && read >= other.read && written >= other.written
}
internal data class DiskRate(val start: DiskCountersAt,val end: DiskCountersAt,val read: ULong,val write: ULong)
internal data class DiskReading(val device: DiskDevice,val observed: DiskCountersAt,val rate: DiskRate?)

private fun String.number(): ULong? = toULongOrNull()?.takeIf { it.toString() == this }

private fun diskReading(row: PanelRow): DiskReading? {
    if (row.id.isBlank() || row.id != row.title) return null
    val values = row.state.split(' ',limit = 12)
    if ((values.size != 7 && values.size != 11) || values[0] != "disk-io/1") return null
    val major = values[1].toUIntOrNull()?.takeIf { it.toString() == values[1] } ?: return null
    val minor = values[2].toUIntOrNull()?.takeIf { it.toString() == values[2] } ?: return null
    val device = DiskDevice(row.id,major,minor)
    fun at(index: Int) = values[index].number()?.let { tick ->
        values[index + 1].number()?.let { read ->
            values[index + 2].number()?.let { write -> DiskCountersAt(tick,read,write) }
        }
    }
    val end = at(3) ?: return null
    if (values.size == 7) return DiskReading(device,end,null).takeIf { values[6] == "-" }
    val start = at(6) ?: return null
    val read = values[9].number() ?: return null
    val write = values[10].number() ?: return null
    val rate = if (end.centiseconds > start.centiseconds && end.isNotBefore(start))
        DiskRate(start,end,read,write) else null
    return DiskReading(device,end,rate)
}

internal data class DiskIoDetails(
    val selectedDevice: DiskDevice? = null,
    val devices: List<DiskReading> = emptyList(),
    val samples: List<DiskRate> = emptyList(),
) {
    val selected get() = devices.firstOrNull { it.device == selectedDevice }
    val rate get() = samples.lastOrNull()

    fun observe(rows: List<PanelRow>): DiskIoDetails {
        val names = rows.groupingBy(PanelRow::id).eachCount()
        val previous = devices.associateBy(DiskReading::device)
        val reported = rows.mapNotNull { row ->
            val reading = row.takeIf { names[it.id] == 1 }?.let(::diskReading) ?: return@mapNotNull null
            val start = reading.rate?.start
            val last = previous[reading.device]?.observed
            // A reset or overlapping/backward window breaks continuity.
            // Keep the new baseline so a later valid pair can recover.
            if (start != null && last != null && !start.isNotBefore(last)) reading.copy(rate = null) else reading
        }
        val device = selectedDevice ?: reported.firstOrNull()?.device
        val next = reported.firstOrNull { it.device == device }?.rate
        val series = if (next == null) emptyList() else samples.takeLast(DISK_IO_SAMPLE_LIMIT - 1) + next
        return DiskIoDetails(device,reported,series)
    }

    fun select(device: DiskDevice): DiskIoDetails {
        if (device == selectedDevice) return this
        val reading = devices.firstOrNull { it.device == device } ?: return this
        return copy(selectedDevice = device,samples = listOfNotNull(reading.rate))
    }

    fun unavailable() = DiskIoDetails(selectedDevice = selectedDevice)

    val timePositions: List<Float> get() {
        if (samples.size < 2) return emptyList()
        val first = samples.first().end.centiseconds
        val span = samples.last().end.centiseconds - first
        if (span == 0uL) return emptyList()
        return samples.map { ((it.end.centiseconds - first).toDouble() / span.toDouble()).toFloat() }
    }
}
