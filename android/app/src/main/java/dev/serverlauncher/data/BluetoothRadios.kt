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
