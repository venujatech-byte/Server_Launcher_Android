package dev.serverlauncher.data

import uniffi.server_launcher_core.PanelRow

internal enum class RadioBlock { Unblocked, Software, Hardware, Both }

internal data class BluetoothRadio(val id: String,val block: RadioBlock)

/** An rfkill report is only a block state, not evidence of power, discovery or connectivity. */
internal fun bluetoothRadios(rows: List<PanelRow>): List<BluetoothRadio> {
    val names = rows.groupingBy(PanelRow::id).eachCount()
    return rows.mapNotNull { row ->
        val index = row.id.removePrefix("rfkill")
        if (index == row.id || index.toUIntOrNull()?.toString() != index || row.title != row.id ||
            row.detail != "Bluetooth radio switch" || row.state.isNotEmpty() || names[row.id] != 1) return@mapNotNull null
        val block = when (row.subtitle) {
            "Unblocked" -> RadioBlock.Unblocked
            "Software blocked" -> RadioBlock.Software
            "Hardware blocked" -> RadioBlock.Hardware
            "Hardware and software blocked" -> RadioBlock.Both
            else -> return@mapNotNull null
        }
        BluetoothRadio(row.id,block)
    }
}


internal data class BluetoothController(val id: String, val links: Int?)

/** The remote probe returns counts only; do not accept identifiers or partial records. */
internal fun bluetoothControllers(rows: List<PanelRow>): List<BluetoothController> {
    val names = rows.groupingBy(PanelRow::id).eachCount()
    return rows.mapNotNull { row ->
        val index = row.id.removePrefix("hci")
        val number = index.toIntOrNull()
        if (index == row.id || number == null || number < 0 || number.toString() != index ||
            row.title != row.id || row.detail != "Bluetooth kernel link objects" ||
            row.state.isNotEmpty() || names[row.id] != 1) return@mapNotNull null
        val count = if (row.subtitle == "-") null else {
            val parsed = row.subtitle.toIntOrNull()
            if (parsed == null || parsed !in 0..128 || parsed.toString() != row.subtitle) return@mapNotNull null
            parsed
        }
        BluetoothController(row.id,count)
    }.sortedBy { it.id.removePrefix("hci").toInt() }
}
