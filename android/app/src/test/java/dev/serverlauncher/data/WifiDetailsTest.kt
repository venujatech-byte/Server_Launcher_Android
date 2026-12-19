package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.PanelRow

class WifiDetailsTest {
    private fun reading(name: String,signal: Int,quality: Int = 55,noise: Int = -256) =
        PanelRow(name,name,"Signal $signal","Quality $quality · Noise $noise · Driver units","")

    @Test fun preservesDriverValuesAndDoesNotSelectLargestNumberAsStrongest() {
        val detail = WifiDetails().observe(listOf(reading("wlan0",-53),reading("wlan1",194,126,0)))
        assertEquals(WifiReading("wlan0",-53,55,-256),detail.selected)
        assertEquals(WifiReading("wlan1",194,126,0),detail.interfaces[1])
        assertEquals(listOf(-53),detail.signalSamples)
        assertTrue(detail.chart().isEmpty())
    }

    @Test fun chartDoesNotMixInterfacesAndUsesObservedRange() {
        val detail = WifiDetails().observe(listOf(reading("wlan0",-53),reading("wlan1",95)))
            .observe(listOf(reading("wlan1",12),reading("wlan0",-45)))
        assertEquals(listOf(-53,-45),detail.signalSamples)
        assertEquals(listOf(.1f,.9f),detail.chart())
        val selected = detail.select("wlan1")
        assertEquals(listOf(12),selected.signalSamples)
        assertSame(selected,selected.select("wlan1"))
        assertSame(selected,selected.select("removed3"))
        assertEquals(listOf(12,12),selected.observe(listOf(reading("wlan1",12))).signalSamples)
        assertEquals(listOf(.5f,.5f),selected.observe(listOf(reading("wlan1",12))).chart())
    }

    @Test fun missingDuplicatedOrFailedSnapshotsBreakHistoryAndKeepSelection() {
        val start = WifiDetails().observe(listOf(reading("wlan0",-45))).observe(listOf(reading("wlan0",-47)))
        val other = reading("wlan1",0)
        for (missing in listOf(start.observe(emptyList()),start.observe(listOf(other)),start.unavailable(),
                start.observe(listOf(reading("wlan0",-43),reading("wlan0",-42),other)),
                start.observe(listOf(reading("wlan0",-43),reading("wlan0",-42).copy(detail = "invalid"),other)))) {
            assertNull(missing.selected)
            assertEquals("wlan0",missing.selectedName)
            assertTrue(missing.chart().isEmpty())
            assertEquals(listOf(-40),missing.observe(listOf(reading("wlan0",-40))).signalSamples)
        }
    }

    @Test fun acceptsOnlyTheExistingCompleteDriverMetricContract() {
        val valid = reading("wlx4a0b1c2d3e4f",0)
        assertEquals(0,WifiDetails().observe(listOf(valid)).selected?.signal)
        for (invalid in listOf(
            valid.copy(subtitle = "Signal -53 dBm"),valid.copy(subtitle = "Signal --3"),
            valid.copy(subtitle = "Signal +3"),valid.copy(subtitle = "Signal 03"),
            valid.copy(subtitle = "Signal 2147483648"),
            valid.copy(detail = "Quality 82% · Noise -90 · Driver units"),
            valid.copy(detail = "Quality 82 · Noise -90 dBm · Driver units"),
            valid.copy(detail = "Quality 82 · Noise -90 · Driver units · SSID fake"),
            valid.copy(title = "Wi-Fi router"),valid.copy(state = "Connected"),
            valid.copy(id = "wlan 0",title = "wlan 0"),valid.copy(id = "wlan:0",title = "wlan:0"),
        )) assertNull(invalid.toString(),WifiDetails().observe(listOf(invalid)).selected)
    }

    @Test fun boundedHistoryAndExtremeSignedDriverValuesRemainFinite() {
        var detail = WifiDetails()
        repeat(WIFI_SAMPLE_LIMIT + 7) { detail = detail.observe(listOf(reading("wlan0",it))) }
        assertEquals((7 until WIFI_SAMPLE_LIMIT + 7).toList(),detail.signalSamples)
        val extremes = WifiDetails().observe(listOf(reading("wlan1",Int.MIN_VALUE)))
            .observe(listOf(reading("wlan1",Int.MAX_VALUE)))
        assertEquals(listOf(.1f,.9f),extremes.chart())
    }
}
