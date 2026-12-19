package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.PanelRow

class TemperatureDetailsTest {
    private fun value(id: String,label: String,celsius: Float) =
        PanelRow(id,label,"$celsius °C","","")

    @Test fun absenceAndOneMeasuredSampleHaveNoTrendPeakOrAverage() {
        val empty = TemperatureDetails().observe(emptyList())
        assertNull(empty.selected)
        assertNull(empty.latest)
        assertNull(empty.peak)
        assertNull(empty.average)
        assertTrue(empty.chart().isEmpty())
        val single = empty.observe(listOf(value("/sensor/a","Measured sensor",-2.5f)))
        assertEquals(TemperatureSource("/sensor/a","Measured sensor"),single.selected)
        assertEquals(-2.5f,single.latest)
        assertNull(single.peak)
        assertNull(single.average)
        assertTrue(single.chart().isEmpty())
    }

    @Test fun hottestIsOnlyTheDefaultRefreshKeepsExactSelectedSensorAndPickingSeedsOneValue() {
        val first = TemperatureDetails().observe(listOf(value("a","Sensor A",52f),value("b","Sensor B",40f)))
        val next = first.observe(listOf(value("b","Sensor B",80f),value("a","Sensor A",55f)))
        assertEquals(first.selected,next.selected)
        assertEquals(listOf(52f,55f),next.points)
        assertEquals(55f,next.peak)
        assertEquals(53.5f,next.average)
        assertSame(next,next.select(TemperatureSource("a","Sensor A")))
        val scopeB = next.select(TemperatureSource("b","Sensor B"))
        assertEquals(listOf(80f),scopeB.points)
        assertTrue(scopeB.chart().isEmpty())
        assertNull(scopeB.peak)
        assertNull(scopeB.average)
        val third = scopeB.observe(listOf(value("a","Sensor A",40f),value("b","Sensor B",42f)))
        assertEquals(listOf(80f,42f),third.points)
        assertEquals(80f,third.peak)
        assertEquals(61f,third.average)
    }

    @Test fun missingRenamedOrDuplicateIdentityNeverBorrowsAnotherSeries() {
        val initial = TemperatureDetails().observe(listOf(value("a","Sensor A",52f)))
            .observe(listOf(value("a","Sensor A",57f)))
        val swapped = initial.observe(listOf(value("a","Reassigned A",32f),value("b","Sensor A",80f)))
        assertEquals(initial.selected,swapped.selected)
        assertNull(swapped.latest)
        assertNull(swapped.average)
        assertSame(swapped,swapped.select(initial.selected!!))
        val duplicate = initial.observe(listOf(value("a","Sensor A",20f),value("a","Sensor A",50f)))
        assertTrue(duplicate.readings.isEmpty())
        assertTrue(duplicate.points.isEmpty())
        val resumed = swapped.observe(listOf(value("a","Sensor A",41f)))
        assertEquals(listOf(41f),resumed.points)
        assertNull(resumed.peak)
        val failed = initial.unavailable()
        assertEquals(initial.selected,failed.selected)
        assertTrue(failed.readings.isEmpty())
        assertTrue(failed.chart().isEmpty())
    }

    @Test fun onlyPhysicalRangeCelsiusAndReportedFanRpmAreAccepted() {
        fun row(n: String,value: String) = PanelRow(n,n,value,"","")
        val state = TemperatureDetails().observe(listOf(
            row("hot","301.0 °C"),row("cold","-274 °C"),row("format","50°F"),
            row("nan","NaN °C"),row("huge fan","4294967296 RPM"),row("bare","1650"),
            row("sensor","43.0 °C"),row("fan","1650 RPM"),row("stopped fan","0 RPM"),
        ))
        assertEquals(listOf(43f),state.points)
        assertEquals(listOf(1650u,0u),state.fans.map { it.rpm })
        assertEquals(listOf("sensor"),state.readings.map { it.source.id })
    }

    @Test fun recentHistoryIsBoundedAndFlatOrNegativePlotsStayInFrame() {
        var series = TemperatureDetails()
        repeat(50) { series = series.observe(listOf(value("a","Sensor A",-(it.toFloat())))) }
        assertEquals(TEMPERATURE_SAMPLE_LIMIT,series.points.size)
        assertEquals(-26f,series.peak)
        assertEquals(-37.5f,series.average)
        assertTrue(series.chart().all { it in 0.09f..0.91f })
        assertTrue(series.chart().first() > series.chart().last())
        val flat = TemperatureDetails().observe(listOf(value("a","Sensor A",5f)))
            .observe(listOf(value("a","Sensor A",5f)))
        assertEquals(listOf(.5f,.5f),flat.chart())
    }
}
