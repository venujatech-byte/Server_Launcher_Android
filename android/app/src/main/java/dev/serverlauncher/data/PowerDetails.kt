package dev.serverlauncher.data

import uniffi.server_launcher_core.PanelRow

internal const val POWER_SAMPLE_LIMIT = 24
internal data class WattReading(val display: String, val watts: Float)
internal data class PowerSupply(
    val name: String,
    val charge: Int?,
    val status: String?,
    val power: WattReading? = null,
    val voltage: String? = null,
    val cycles: ULong? = null,
    val capacityRatio: String? = null,
    val condition: String? = null,
    val temperature: String? = null,
    val driverRemainingSeconds: Int? = null,
)

private val chargeText = Regex("(0|[1-9][0-9]{0,2})%")
private val wattsText = Regex("([0-9]{1,14}\\.[0-9]{2}) W")
private val voltsText = Regex("([0-9]{1,14}\\.[0-9]{2}) V")
private val cyclesText = Regex("([0-9]{1,20}) cycles")
private val remainingText = Regex("Driver remaining ([1-9][0-9]{0,5}) s")
private val ratioText = Regex("Full/design ([0-9]{1,22}\\.[0-9]%)")
private val phoneMilliVolts = Regex("([1-9][0-9]{0,9}) mV")
private val phoneTemp = Regex("(-?[0-9]{1,3}\\.[0-9]) °C")
private fun charge(text: String?) = text?.let(chargeText::matchEntire)?.groupValues?.get(1)
    ?.toIntOrNull()?.takeIf { it in 0..100 }

private fun PowerSupply.readingsPresent() =
    charge != null || status != null || voltage != null || condition != null || temperature != null

/** Each Linux row is one reported supply from the existing bounded power_supply query. */
private fun remoteSupplies(rows: List<PanelRow>): List<PowerSupply> {
    val ids = rows.groupingBy(PanelRow::id).eachCount()
    return rows.mapNotNull { row ->
        if (row.id.isBlank() || row.id != row.title || ids[row.id] != 1) return@mapNotNull null
        val percent = charge(row.state) ?: return@mapNotNull null
        val fields = row.detail.split(" · ")
        fun reading(pattern: Regex) = fields.mapNotNull(pattern::matchEntire).singleOrNull()
        val watts = reading(wattsText)?.let {
            it.groupValues[1].toFloatOrNull()?.takeIf { n -> n.isFinite() }?.let { n -> WattReading(it.value,n) }
        }
        val voltage = reading(voltsText)?.takeIf { (it.groupValues[1].toDoubleOrNull() ?: 0.0) > 0.0 }?.value
        val cycles = reading(cyclesText)?.groupValues?.get(1)?.toULongOrNull()?.takeIf { it > 0uL }
        val remaining = if (row.subtitle == "Discharging") reading(remainingText)?.groupValues?.get(1)
            ?.toIntOrNull()?.takeIf { it in 1..604_800 } else null
        PowerSupply(row.id,percent,row.subtitle.takeIf { it.isNotBlank() },watts,voltage,cycles,
            reading(ratioText)?.groupValues?.get(1),driverRemainingSeconds = remaining)
    }
}

/** Sticky Android battery fields do not provide a watt measurement or a health percentage. */
private fun phoneSupply(rows: List<PanelRow>): PowerSupply? {
    fun field(id: String) = rows.singleOrNull { it.id == id }?.subtitle?.takeUnless(String::isBlank)
    return PowerSupply("phone",charge(field("power")),field("status"),
        voltage = field("voltage")?.takeIf { phoneMilliVolts.matches(it) },
        condition = field("health"),temperature = field("temp")?.takeIf { phoneTemp.matches(it) })
        .takeIf(PowerSupply::readingsPresent)
}

internal data class PowerDetails(
    val selectedName: String? = null,
    val supplies: List<PowerSupply> = emptyList(),
    val samples: List<WattReading> = emptyList(),
    val remainingEstimate: Int? = null,
    private val previousEstimateSeen: Boolean = false,
) {
    val selected get() = supplies.firstOrNull { it.name == selectedName }

    fun observe(rows: List<PanelRow>, local: Boolean): PowerDetails {
        val next = if (local) listOfNotNull(phoneSupply(rows)) else remoteSupplies(rows)
        val name = selectedName ?: (next.firstOrNull { it.power != null } ?: next.firstOrNull())?.name
        val active = next.firstOrNull { it.name == name }
        val previous = selected
        val sameSeries = active != null && previous != null && active.name == previous.name &&
            active.status == previous.status
        val watts = active?.power
        val recent = if (watts == null) emptyList()
            else (if (sameSeries) samples.takeLast(POWER_SAMPLE_LIMIT - 1) else emptyList()) + watts
        val reported = if (local) null else active?.driverRemainingSeconds
        return PowerDetails(name,next,recent,reported?.takeIf { sameSeries && previousEstimateSeen },
            previousEstimateSeen = reported != null)
    }

    fun select(name: String): PowerDetails {
        if (selectedName == name) return this
        val supply = supplies.firstOrNull { it.name == name } ?: return this
        return copy(selectedName = name,samples = listOfNotNull(supply.power),
            remainingEstimate = null,previousEstimateSeen = false)
    }

    fun unavailable() = PowerDetails(selectedName = selectedName)
}
