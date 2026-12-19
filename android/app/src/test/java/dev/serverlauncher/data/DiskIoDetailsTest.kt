package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.PanelRow

class DiskIoDetailsTest {
    private val unit = DiskDevice("sda",8u,0u)
    private fun row(state: String,name: String = "sda") = PanelRow(name,name,"","",state)
    private fun sample(start: Int,end: Int,base: Int = 10,major: Int = 8,minor: Int = 0,name: String = "sda"): PanelRow {
        val read = (100L * 10 / (end - start))
        val write = (100L * 20 / (end - start))
        return row("disk-io/1 $major $minor $end ${base + 10} ${base + 20} $start $base $base $read $write",name)
    }

    @Test fun pairedRatesAndTrendUseActualUnevenElapsedPositions() {
        val first = DiskIoDetails().observe(listOf(sample(100,200)))
        assertEquals(10uL,first.rate?.read)
        assertEquals(20uL,first.rate?.write)
        assertTrue(first.timePositions.isEmpty())
        val final = first.observe(listOf(sample(450,500,40))).observe(listOf(sample(500,600,60)))
        assertEquals(listOf(10uL,20uL,10uL),final.samples.map { it.read })
        assertEquals(listOf(0f,.75f,1f),final.timePositions)
        assertEquals(600uL,final.rate?.end?.centiseconds)
    }

    @Test fun reusedNameWithNewKernelIdentityNeverJoinsOldValues() {
        val before = DiskIoDetails().observe(listOf(sample(100,200)))
        val replaced = before.observe(listOf(sample(200,300,100,major = 9)))
        assertEquals(unit,replaced.selectedDevice)
        assertNull(replaced.selected)
        assertNull(replaced.rate)
        assertTrue(replaced.samples.isEmpty())
        val picked = replaced.select(DiskDevice("sda",9u,0u))
        assertEquals(listOf(10uL),picked.samples.map { it.read })
        assertTrue(picked.timePositions.isEmpty())
    }

    @Test fun validCurrentCounterDoesNotFillAResetOverlapOrMissingBaseline() {
        val original = DiskIoDetails().observe(listOf(sample(100,200,100)))
        val reset = original.observe(listOf(sample(220,320,90)))
        assertNull(reset.rate)
        assertNull(reset.selected?.rate)
        val recovered = reset.observe(listOf(sample(320,420,120)))
        assertEquals(1,recovered.samples.size)
        assertNull(recovered.observe(listOf(sample(399,499,160))).rate)
        for (invalid in listOf(
            row("disk-io/1 8 0 520 160 180 -"),
            row("disk-io/1 8 0 520 160 180 520 130 150 10 20"),
            row("disk-io/1 8 0 520 160 180 420 170 150 10 20"),
            row("disk-io/1 8 0 520 160 180 420 130 190 10 20"),
        )) {
            val missing = recovered.observe(listOf(invalid))
            assertNull(missing.rate)
            assertTrue(missing.samples.isEmpty())
            assertEquals(unit,missing.selected?.device)
        }
    }

    @Test fun measuredZeroIsNotAnUnavailablePairAndMalformedRowsAreNotDevices() {
        val idle = DiskIoDetails().observe(listOf(row("disk-io/1 8 0 200 30 40 100 30 40 0 0")))
        assertEquals(0uL,idle.rate?.read)
        assertEquals(0uL,idle.rate?.write)
        val good = sample(100,200)
        for (bad in listOf(
            good.copy(title = "sdb"),row("disk-io/1 08 0 200 30 40 -"),
            row("disk-io/1 8 4294967296 200 30 40 -"),row("disk-io/1 8 0 200 -30 40 -"),
            row("disk-io/1 8 0 200 30 40 - extra"),row("disk-io/1 8 0 200 30 40 100 30 40 0 0 garbage"),
        )) assertTrue(DiskIoDetails().observe(listOf(bad)).devices.isEmpty())
        assertTrue(DiskIoDetails().observe(listOf(good,good.copy(state = "bad"))).devices.isEmpty())
    }

    @Test fun aVisitKeepsOnlyTheBoundedSelectedSeries() {
        var detail = DiskIoDetails()
        repeat(DISK_IO_SAMPLE_LIMIT + 3) { i ->
            detail = detail.observe(listOf(sample(i * 100,(i + 1) * 100,i * 25)))
        }
        assertEquals(DISK_IO_SAMPLE_LIMIT,detail.samples.size)
        assertEquals(400uL,detail.samples.first().end.centiseconds)
        assertEquals(0f,detail.timePositions.first())
        assertEquals(1f,detail.timePositions.last())
        assertEquals(unit,detail.unavailable().selectedDevice)
        assertTrue(detail.unavailable().samples.isEmpty())
    }
}
