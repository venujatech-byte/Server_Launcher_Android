package dev.serverlauncher.data

import uniffi.server_launcher_core.PanelRow

internal const val WIFI_SAMPLE_LIMIT = 24

// These are signed values from /proc/net/wireless, not percentages, dBm, or link speeds.
internal data class WifiReading(val name: String, val signal: Int, val quality: Int, val noise: Int)

private val wifiCounters = Regex("Quality (-?[0-9]+) · Noise (-?[0-9]+) · Driver units")
private fun String.driverValue(): Int? = toIntOrNull()?.takeIf { it.toString() == this }

private fun PanelRow.wifiReading(): WifiReading? {
    if (id != title || state.isNotEmpty() || id.isBlank() || id == "." || id == ".." ||
        id.length > 15 || id.any { it.isWhitespace() || it.isISOControl() || it == '/' || it == ':' }) return null
    val signal = subtitle.removePrefix("Signal ").takeUnless { it == subtitle }?.driverValue() ?: return null
    val values = wifiCounters.matchEntire(detail)?.groupValues ?: return null
    return WifiReading(id,signal,values[1].driverValue() ?: return null,values[2].driverValue() ?: return null)
}

internal data class WifiDetails(
    val selectedName: String? = null,
    val interfaces: List<WifiReading> = emptyList(),
    val signalSamples: List<Int> = emptyList(),
) {
    val selected get() = interfaces.firstOrNull { it.name == selectedName }

    fun observe(rows: List<PanelRow>): WifiDetails {
        val names = rows.groupingBy(PanelRow::id).eachCount()
        val readings = rows.mapNotNull { it.takeIf { names[it.id] == 1 }?.wifiReading() }
        val name = selectedName ?: readings.firstOrNull()?.name
        val signal = readings.firstOrNull { it.name == name }?.signal
        return WifiDetails(name,readings,
            if (signal == null) emptyList() else signalSamples.takeLast(WIFI_SAMPLE_LIMIT - 1) + signal)
    }

    fun select(name: String): WifiDetails {
        if (name == selectedName) return this
        val reading = interfaces.firstOrNull { it.name == name } ?: return this
        return copy(selectedName = name,signalSamples = listOf(reading.signal))
    }

    fun unavailable() = WifiDetails(selectedName = selectedName)

    // The illustration scales to the observed values, not to a claimed driver range.
    fun chart(): List<Float> {
        if (signalSamples.size < 2) return emptyList()
        val low = signalSamples.min().toDouble()
        val high = signalSamples.max().toDouble()
        if (low == high) return List(signalSamples.size) { .5f }
        return signalSamples.map { (.1 + .8 * (it - low) / (high - low)).toFloat() }
    }
}
