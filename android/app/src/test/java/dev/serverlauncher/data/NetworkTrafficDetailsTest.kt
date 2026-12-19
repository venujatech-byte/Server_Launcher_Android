package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.PanelRow

class NetworkTrafficDetailsTest {
    private fun capture(name: String,received: String,sent: String,rx: String? = null,tx: String? = null) =
        PanelRow(name,name,"↓ $received · ↑ $sent",
            if (rx != null && tx != null) "↓ $rx · ↑ $tx" else "Rate unavailable","")

    @Test fun nativeNetworkRowExposesBothDirectionsAndTheirUnits() {
        val state = NetworkTrafficDetails().observe(listOf(
            capture("lo","42 B","128 B","0 B/s","0 B/s"),
            capture("eth0","2.0 KiB","612 B","1.0 KiB/s","256 B/s")
        ))
        assertEquals("eth0",state.selectedName)
        assertEquals(TrafficAmount("2.0 KiB",2048.0),state.selected?.totals?.receive)
        assertEquals(TrafficAmount("612 B",612.0),state.selected?.totals?.transmit)
        assertEquals(TrafficAmount("1.0 KiB/s",1024.0),state.selected?.rates?.receive)
        assertEquals(TrafficAmount("256 B/s",256.0),state.selected?.rates?.transmit)
        assertEquals(listOf(TrafficAmount("1.0 KiB/s",1024.0)),state.downloadSamples)
    }

    @Test fun interfaceChoiceKeepsOnlyTheSelectedObservedRateAndNoOverlapTotals() {
        val first = NetworkTrafficDetails().observe(listOf(
            capture("eth0","2.0 KiB","612 B","1.0 KiB/s","256 B/s"),
            capture("tun0","512 B","128 B","42 B/s","24 B/s")
        ))
        val second = first.observe(listOf(
            capture("tun0","1.0 KiB","200 B","128 B/s","48 B/s"),
            capture("eth0","4.0 KiB","720 B","2.0 KiB/s","128 B/s")
        ))
        assertEquals("eth0",second.selectedName)
        assertEquals(listOf(1024.0,2048.0),second.downloadSamples.map { it.bytes })
        assertEquals(4096.0,second.selected!!.totals.receive.bytes,0.0)
        val tunnel = second.select("tun0")
        assertEquals(listOf(128.0),tunnel.downloadSamples.map { it.bytes })
        assertEquals(1024.0,tunnel.selected!!.totals.receive.bytes,0.0)
        assertSame(tunnel,tunnel.select("not enumerated"))
    }

    @Test fun resetsGapsAndAmbiguousIdentityDoNotBlendRateHistory() {
        val seen = NetworkTrafficDetails().observe(listOf(capture("eth0","300 B","50 B","30 B/s","4 B/s")))
        val reset = seen.observe(listOf(capture("eth0","250 B","70 B","40 B/s","10 B/s")))
        assertEquals(listOf(40.0),reset.downloadSamples.map { it.bytes })
        val noRate = reset.observe(listOf(capture("eth0","500 B","125 B")))
        assertNull(noRate.selected?.rates)
        assertTrue(noRate.downloadSamples.isEmpty())
        assertEquals(500.0,noRate.selected!!.totals.receive.bytes,0.0)
        val duplicate = reset.observe(List(2) { capture("eth0","300 B","50 B","30 B/s","4 B/s") })
        assertNull(duplicate.selected)
        assertTrue(duplicate.downloadSamples.isEmpty())
        val other = reset.observe(listOf(capture("tun0","300 B","50 B","30 B/s","4 B/s")))
        assertEquals("eth0",other.selectedName)
        assertNull(other.selected)
        assertTrue(other.downloadSamples.isEmpty())
        assertEquals("eth0",other.unavailable().selectedName)
    }

    @Test fun malformedAndUnsupportedRatesNeverReadAsZero() {
        val wrong = listOf(
            capture("m1","12MB","600 B","1.0 KiB/s","4 B/s"),
            capture("m2","NaN B","40 B"),
            capture("m3","18446744073709551616 B","40 B"),
            PanelRow("eth0","not the same device","↓ 12 B · ↑ 20 B","Rate unavailable",""),
            capture("valid","12 B","40 B","5 B/s","2 B/s · extra"),
        )
        val state = NetworkTrafficDetails().observe(wrong)
        assertEquals(listOf("valid"),state.interfaces.map { it.name })
        assertEquals(12.0,state.selected!!.totals.receive.bytes,0.0)
        assertNull(state.selected?.rates)
        assertTrue(state.downloadSamples.isEmpty())
    }

    @Test fun realZeroRatesAndBoundedRecentSamplesRemainDistinctFromMissing() {
        var state = NetworkTrafficDetails()
        repeat(50) {
            state = state.observe(listOf(capture("eth0","$it B","$it B","0 B/s","0 B/s")))
        }
        assertEquals(TRAFFIC_SAMPLE_LIMIT,state.downloadSamples.size)
        assertTrue(state.downloadSamples.all { it.bytes == 0.0 && it.display == "0 B/s" })
        assertEquals("0 B/s",state.selected?.rates?.transmit?.display)
    }
}
