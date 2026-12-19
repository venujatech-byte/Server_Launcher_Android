package dev.serverlauncher.data

import java.util.Locale
import uniffi.server_launcher_core.PanelRow

internal data class StorageVolume(
    val mount: String,
    val source: String = "",
    val used: ULong,
    val capacity: ULong,
    val available: ULong?,
) {
    // Not df Use%: the denominator is total capacity, including reserved blocks.
    val fraction: Float? get() =
        capacity.takeIf { it > 0uL }?.let { (used.toDouble() / it.toDouble()).toFloat() }
}

private fun String.exactBytes() = toULongOrNull()?.takeIf { it.toString() == this }

internal fun storageMounts(rows: List<PanelRow>): List<StorageVolume> {
    val byName = rows.groupingBy(PanelRow::id).eachCount()
    return rows.mapNotNull { row ->
        if (!row.id.startsWith('/') || row.id != row.title || byName[row.id] != 1 ||
            row.detail.isBlank() || row.state.isNotEmpty()) return@mapNotNull null
        val counters = row.subtitle.split(' ',limit = 4)
        if (counters.size != 3) return@mapNotNull null
        val used = counters[0].exactBytes() ?: return@mapNotNull null
        val total = counters[1].exactBytes()?.takeIf { used <= it } ?: return@mapNotNull null
        val available = counters[2].takeUnless { it == "-" }?.let {
            it.exactBytes()?.takeIf { value -> value <= total - used } ?: return@mapNotNull null
        }
        StorageVolume(row.id,row.detail,used,total,available)
    }
}

internal fun appStorageVolume(total: Long,free: Long,available: Long): StorageVolume? {
    if (total < 0 || free !in 0L..total) return null
    return StorageVolume("",used = (total - free).toULong(),capacity = total.toULong(),
        available = available.takeIf { it in 0L..free }?.toULong())
}

internal fun formatStorageBytes(bytes: ULong): String {
    if (bytes < 1024uL) return "$bytes B"
    val units = listOf("KiB","MiB","GiB","TiB","PiB","EiB")
    var size = bytes.toDouble() / 1024.0
    for (unit in units) {
        if (size < 1024.0 || unit == "EiB") return String.format(Locale.ROOT,"%.1f %s",size,unit)
        size /= 1024.0
    }
    error("Missing storage unit")
}
