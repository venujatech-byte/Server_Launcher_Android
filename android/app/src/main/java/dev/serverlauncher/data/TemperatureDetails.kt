package dev.serverlauncher.data

import uniffi.server_launcher_core.PanelRow

internal const val TEMPERATURE_SAMPLE_LIMIT = 24

internal data class TemperatureSource(val id: String, val label: String)
internal data class TemperatureReading(val source: TemperatureSource, val degrees: Float)
internal data class TemperatureFan(val source: TemperatureSource, val rpm: UInt)

private val degreesText = Regex("-?[0-9]{1,3}(?:\\.[0-9]{1,3})? °C")
private val rpmText = Regex("[0-9]{1,10} RPM")

/** Histories are visit-local. Missing or ambiguous identity breaks the series. */
internal data class TemperatureDetails(
    val selected: TemperatureSource? = null,
    val readings: List<TemperatureReading> = emptyList(),
    val fans: List<TemperatureFan> = emptyList(),
    val points: List<Float> = emptyList(),
) {
    val latest get() = points.lastOrNull()
    val peak get() = points.takeIf { it.size >= 2 }?.maxOrNull()
    val average get() = points.takeIf { it.size >= 2 }?.average()?.toFloat()

    fun observe(rows: List<PanelRow>): TemperatureDetails {
        val ids = rows.groupingBy(PanelRow::id).eachCount()
        val temperatures = ArrayList<TemperatureReading>()
        val speeds = ArrayList<TemperatureFan>()
        for (row in rows) {
            if (row.id.isBlank() || ids[row.id] != 1) continue
            val source = TemperatureSource(row.id,row.title.ifBlank { row.id })
            val raw = row.subtitle
            when {
                degreesText.matches(raw) -> raw.removeSuffix(" °C").toFloatOrNull()
                    ?.takeIf { it in -273.2f..300f }?.let { temperatures.add(TemperatureReading(source,it)) }
                rpmText.matches(raw) -> raw.removeSuffix(" RPM").toUIntOrNull()
                    ?.let { speeds.add(TemperatureFan(source,it)) }
            }
        }
        val current = selected ?: temperatures.maxByOrNull(TemperatureReading::degrees)?.source
        val reading = temperatures.firstOrNull { it.source == current }
        val recent = if (reading == null) emptyList()
            else points.takeLast(TEMPERATURE_SAMPLE_LIMIT - 1) + reading.degrees
        return TemperatureDetails(current,temperatures,speeds,recent)
    }

    fun select(source: TemperatureSource): TemperatureDetails {
        if (source == selected) return this
        val reading = readings.firstOrNull { it.source == source } ?: return this
        // Seed with the real value from the displayed sample, never another sensor's history.
        return copy(selected = source,points = listOf(reading.degrees))
    }

    fun unavailable() = TemperatureDetails(selected = selected)

    fun chart(): List<Float> {
        if (points.size < 2) return emptyList()
        val minimum = points.min()
        val maximum = points.max()
        if (minimum == maximum) return List(points.size) { .5f }
        return points.map { .1f + .8f * (it - minimum) / (maximum - minimum) }
    }
}
