package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.PanelRow

class BluetoothRadiosTest {
    private fun radio(id: String,block: String) = PanelRow(id,id,block,"Bluetooth radio switch","")

    @Test fun distinguishesAllFourObservedSwitchStates() {
        val names = listOf("Unblocked","Software blocked","Hardware blocked","Hardware and software blocked")
        val expected = RadioBlock.entries.mapIndexed { i,status -> BluetoothRadio("rfkill$i",status) }
        assertEquals(expected,bluetoothRadios(names.mapIndexed { i,status -> radio("rfkill$i",status) }))
    }

    @Test fun noReportsDoesNotBecomeAnUnblockedSwitchOrAnAdapterCount() {
        val genuine = radio("rfkill2","Hardware blocked")
        assertTrue(bluetoothRadios(emptyList()).isEmpty())
        val malformedRows = listOf(radio("hci0","Unblocked"),radio("rfkill01","Unblocked"),
            radio("rfkill4294967296","Unblocked"),radio("rfkill1","Connected"),genuine.copy(state = "Paired"),
            genuine.copy(detail = "Adapter"),genuine.copy(title = "Some headphones"))
        for (entry in malformedRows) assertTrue(entry.toString(),bluetoothRadios(listOf(entry)).isEmpty())
        assertEquals(listOf(BluetoothRadio("rfkill2",RadioBlock.Hardware)),
            bluetoothRadios(malformedRows.take(4) + genuine))
    }

    @Test fun duplicateKernelIdsAreAmbiguousEvenIfOneRowIsMalformed() {
        assertEquals(listOf(BluetoothRadio("rfkill5",RadioBlock.Both)),bluetoothRadios(listOf(
            radio("rfkill4","Unblocked"),radio("rfkill5","Hardware and software blocked"),radio("rfkill4","Unknown"),
        )))
    }
}
