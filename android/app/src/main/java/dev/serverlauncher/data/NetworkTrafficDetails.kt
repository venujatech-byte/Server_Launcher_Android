package dev.serverlauncher.data

import uniffi.server_launcher_core.PanelRow

internal const val TRAFFIC_SAMPLE_LIMIT = 24
private val reportedAmount = Regex("(0|[1-9][0-9]{0,19})(?:\\.([0-9]))? (B|KiB|MiB|GiB|TiB|PiB|EiB)")
private val binaryUnits = listOf("B","KiB","MiB","GiB","TiB","PiB","EiB")

/** Rust supplies formatted capture values; the numeric form is for plotting, never billing. */
internal data class TrafficAmount(val display: String, val bytes: Double)
internal data class TrafficDirectionPair(val receive: TrafficAmount, val transmit: TrafficAmount)
internal data class InterfaceTraffic(val name: String, val totals: TrafficDirectionPair, val rates: TrafficDirectionPair?)

private fun amount(text: String, rate: Boolean): TrafficAmount? {
    if (rate && !text.endsWith("/s")) return null
    val parsed = reportedAmount.matchEntire(if (rate) text.dropLast(2) else text) ?: return null
    val unit = binaryUnits.indexOf(parsed.groupValues[3])
    val integral = parsed.groupValues[1].toULongOrNull() ?: return null
    val decimal = parsed.groupValues[2]
    if ((unit == 0) != decimal.isEmpty()) return null
    val bytes = (integral.toDouble() + (decimal.toIntOrNull() ?: 0) / 10.0) * Math.scalb(1.0,unit * 10)
    return bytes.takeIf { it <= ULong.MAX_VALUE.toDouble() }?.let { TrafficAmount(text,it) }
}

private fun pairs(text: String, rate: Boolean): TrafficDirectionPair? {
    val (receive, transmit) = text.split(" · ",limit = 2).takeIf { it.size == 2 } ?: return null
    if (!receive.startsWith("↓ ") || !transmit.startsWith("↑ ")) return null
    return TrafficDirectionPair(
        amount(receive.removePrefix("↓ "),rate) ?: return null,
        amount(transmit.removePrefix("↑ "),rate) ?: return null,
    )
}

internal data class NetworkTrafficDetails(
    val selectedName: String? = null,
    val interfaces: List<InterfaceTraffic> = emptyList(),
    val downloadSamples: List<TrafficAmount> = emptyList(),
) {
    val selected get() = interfaces.firstOrNull { it.name == selectedName }

    fun observe(rows: List<PanelRow>): NetworkTrafficDetails {
        val ids = rows.groupingBy(PanelRow::id).eachCount()
        val reported = rows.mapNotNull {
            if (it.id.isBlank() || it.id != it.title || ids[it.id] != 1) return@mapNotNull null
            val totals = pairs(it.subtitle,rate = false) ?: return@mapNotNull null
            InterfaceTraffic(it.id,totals,pairs(it.detail,rate = true))
        }
        val name = selectedName ?: (reported.firstOrNull { it.name != "lo" } ?: reported.firstOrNull())?.name
        val current = reported.firstOrNull { it.name == name }
        val speed = current?.rates?.receive
        val previous = selected?.totals
        // Do not join a counter reset/replacement to a prior observed series.
        val same = current != null && previous != null && current.name == selectedName &&
            current.totals.receive.bytes >= previous.receive.bytes && current.totals.transmit.bytes >= previous.transmit.bytes
        val samples = if (speed == null) emptyList()
            else (if (same) downloadSamples.takeLast(TRAFFIC_SAMPLE_LIMIT - 1) else emptyList()) + speed
        return NetworkTrafficDetails(name,reported,samples)
    }

    fun select(name: String): NetworkTrafficDetails {
        if (name == selectedName) return this
        val reading = interfaces.firstOrNull { it.name == name } ?: return this
        return copy(selectedName = name,downloadSamples = listOfNotNull(reading.rates?.receive))
    }

    fun unavailable() = NetworkTrafficDetails(selectedName = selectedName)
}
