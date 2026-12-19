package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.PanelRow

class PowerDetailsTest {
    private fun supply(name: String,charge: String,status: String,detail: String = "") =
        PanelRow(name,name,status,detail,charge)

    @Test fun splitRealNativeBatteryFieldsWithoutEstimatingHealthOrTime() {
        val data = PowerDetails().observe(listOf(
            supply("BAT1","63%","Discharging","5.80 W · 3.99 V · 20 cycles · Full/design 75.0%")
        ),local = false)
        val reading = requireNotNull(data.selected)
        assertEquals("BAT1",reading.name)
        assertEquals(63,reading.charge)
        assertEquals("Discharging",reading.status)
        assertEquals(WattReading("5.80 W",5.8f),reading.power)
        assertEquals("3.99 V",reading.voltage)
        assertEquals(20uL,reading.cycles)
        assertEquals("75.0%",reading.capacityRatio)
        assertNull(reading.condition)
        assertNull(reading.temperature)
    }

    @Test fun preservesValidZeroAndDeclinesMalformedOrDuplicateMeasurements() {
        val data = PowerDetails().observe(listOf(
            supply("BAT0","0%","Unknown","12 W · 6.40 W · 7.40 W · 0.00 V · 99999999999999999999 cycles"),
            supply("BAT1","90%","Charging","0.00 W · Full/design 102.0%"),
            supply("bad","101%","Charging","4.50 W"),
        ),local = false)
        val bat0 = data.select("BAT0").selected!!
        assertEquals(0,bat0.charge)
        assertNull(bat0.power)
        assertNull(bat0.voltage)
        assertNull(bat0.cycles)
        assertEquals(WattReading("0.00 W",0f),data.selected?.power)
        assertEquals("102.0%",data.selected?.capacityRatio)
        assertEquals(listOf("BAT0","BAT1"),data.supplies.map { it.name })
        assertTrue(data.observe(List(2) { supply("BAT1","26%","Charging","3.00 W") },false).supplies.isEmpty())
    }

    @Test fun samplesStayOnOneRealSupplyAndOneFlowState() {
        val first = PowerDetails().observe(listOf(
            supply("BAT0","31%","Discharging","5.00 W"),supply("BAT1","93%","Full","0.00 W")
        ),local = false)
        val changed = first.observe(listOf(
            supply("BAT1","93%","Full","0.00 W"),supply("BAT0","30%","Discharging","4.00 W")
        ),local = false)
        assertEquals("BAT0",changed.selectedName)
        assertEquals(listOf(5f,4f),changed.samples.map { it.watts })
        val newStatus = changed.observe(listOf(supply("BAT0","31%","Charging","12.00 W")),local = false)
        assertEquals(listOf(12f),newStatus.samples.map { it.watts })
        val otherSlot = changed.select("BAT1")
        assertEquals(listOf(0f),otherSlot.samples.map { it.watts })
        assertSame(changed,changed.select("missing"))
        val removed = changed.observe(listOf(supply("BAT1","93%","Full","0.00 W")),local = false)
        assertEquals("BAT0",removed.selectedName)
        assertNull(removed.selected)
        assertTrue(removed.samples.isEmpty())
    }

    @Test fun remainingShowsLatestDriverAverageOnlyAfterConsecutiveReadingsOfSelectedSupply() {
        fun row(name: String,seconds: Int) = supply(name,"86%","Discharging","Driver remaining ${seconds} s")
        val first = PowerDetails().observe(listOf(row("BAT0",15_320),row("BAT1",5_100)),local = false)
        assertEquals(15_320,first.selected?.driverRemainingSeconds)
        assertNull(first.remainingEstimate)
        val second = first.observe(listOf(row("BAT1",5_090),row("BAT0",15_300)),local = false)
        assertEquals(15_300,second.remainingEstimate)
        val switched = second.select("BAT1")
        assertNull(switched.remainingEstimate)
        assertEquals(5_090,switched.selected?.driverRemainingSeconds)
        val again = switched.observe(listOf(row("BAT1",5_070)),local = false)
        assertNull(again.remainingEstimate)
        assertEquals(5_060,again.observe(listOf(row("BAT1",5_060)),local = false).remainingEstimate)
        val lost = second.observe(listOf(row("BAT1",5_000)),local = false)
        assertNull(lost.selected)
        assertNull(lost.remainingEstimate)
        assertNull(lost.observe(listOf(row("BAT0",15_200)),local = false).remainingEstimate)
        assertNull(second.unavailable().observe(listOf(row("BAT0",15_200)),local = false).remainingEstimate)
    }

    @Test fun remainingClearsOnDropoutOrStatusChangeAndDoesNotBorrowOtherFields() {
        val good = supply("BAT0","0%","Discharging","0.00 W · 0 cycles · Driver remaining 1500 s")
        val first = PowerDetails().observe(listOf(good),local = false)
        val supported = first.observe(listOf(good),local = false)
        assertEquals(1500,supported.remainingEstimate)
        assertEquals(0,supported.selected?.charge)
        assertEquals(WattReading("0.00 W",0f),supported.selected?.power)
        assertNull(supported.selected?.cycles)
        for (row in listOf(
            good.copy(subtitle = "Charging"), good.copy(subtitle = "discharging"), good.copy(detail = "0.00 W"),
            good.copy(detail = "Driver remaining 0 s"),good.copy(detail = "Driver remaining -1 s"),
            good.copy(detail = "Driver remaining 060 s"),good.copy(detail = "Driver remaining 604801 s"),
            good.copy(detail = "Driver remaining 1500 s · Driver remaining 1490 s"),
            good.copy(detail = "Full/design 80.0% · 15.00 W"),
        )) {
            val reset = supported.observe(listOf(row),local = false)
            assertNull(reset.selected?.driverRemainingSeconds)
            assertNull(reset.remainingEstimate)
            assertNull(reset.observe(listOf(good),local = false).remainingEstimate)
        }
    }

    @Test fun phoneCanShowActualChargeConditionAndVoltageWithoutWatts() {
        fun phone(id: String,raw: String) = PanelRow(id,id,raw,"","")
        val seen = PowerDetails().observe(listOf(
            phone("power","79%"),phone("status","Charging"),phone("health","Good"),
            phone("voltage","3950 mV"),phone("temp","31.2 °C"),phone("power_now","14.20 W"),
            phone("time_to_empty_avg","Driver remaining 15300 s")
        ),local = true)
        assertEquals(79,seen.selected?.charge)
        assertEquals("Charging",seen.selected?.status)
        assertEquals("Good",seen.selected?.condition)
        assertEquals("3950 mV",seen.selected?.voltage)
        assertEquals("31.2 °C",seen.selected?.temperature)
        assertNull(seen.selected?.power)
        assertNull(seen.selected?.capacityRatio)
        assertNull(seen.selected?.cycles)
        assertNull(seen.selected?.driverRemainingSeconds)
        assertNull(seen.remainingEstimate)
        assertTrue(seen.samples.isEmpty())
        assertNull(PowerDetails().observe(emptyList(),local = true).selected)
    }

    @Test fun boundedReadingsResetWhenWattsAreMissingOrReadFails() {
        var state = PowerDetails()
        repeat(50) { state = state.observe(listOf(supply("BAT0","80%","Discharging","9.10 W")),local = false) }
        assertEquals(POWER_SAMPLE_LIMIT,state.samples.size)
        assertEquals(9.1f,state.samples.last().watts,0f)
        val gap = state.observe(listOf(supply("BAT0","79%","Discharging","4.20 V")),local = false)
        assertEquals(79,gap.selected?.charge)
        assertNull(gap.selected?.power)
        assertTrue(gap.samples.isEmpty())
        assertTrue(state.unavailable().samples.isEmpty())
        assertEquals("BAT0",state.unavailable().selectedName)
    }
}
