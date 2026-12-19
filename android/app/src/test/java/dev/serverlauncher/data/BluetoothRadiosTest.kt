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
    private fun controller(id: String, count: String) =
        PanelRow(id,id,count,"Bluetooth kernel link objects","")

    @Test fun mixesIndependentRadioAndControllerRowsWithoutInferringDeviceCounts() {
        val rows = listOf(
            controller("hci10","-"), controller("hci2","0"), controller("hci0","128"),
            PanelRow("rfkill5","rfkill5","Unblocked","Bluetooth radio switch",""),
        )
        assertEquals(listOf(BluetoothController("hci0",128),BluetoothController("hci2",0),
            BluetoothController("hci10",null)),bluetoothControllers(rows))
        assertEquals(listOf(BluetoothRadio("rfkill5",RadioBlock.Unblocked)),bluetoothRadios(rows))
    }

    @Test fun onlyCanonicalControllerAndBoundedUnambiguousCountsAreRendered() {
        val rows = listOf(
            controller("hci0","5"), controller("hci0","6"), controller("hci01","1"),
            controller("hci1","129"), controller("hci2","00"), controller("hci3","+2"),
            controller("hci4"," 0"), controller("hci5","0\\n"), controller("hci2:4","0"),
            controller("hci2147483648","0"), controller("hci6","-1"),
            controller("hci7","-").copy(state = "open"), controller("hci8","-").copy(title = "other"),
            controller("hci9","0").copy(detail = "Bluetooth radio switch"),
        )
        assertEquals(emptyList<BluetoothController>(),bluetoothControllers(rows))
    }
}
