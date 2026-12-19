package dev.serverlauncher.ui.screens

import org.junit.Assert.*
import org.junit.Test

class ProjectCpuSeriesTest {
    private val project = "b7aba423fe1e0bec850ac989c34968e1"
    private val invocation = "000aff0102030405060708090a0b0c0d"
    private fun reading(clock: ULong, cpu: ULong, manager: String = ":1.7", run: String = invocation,
                        id: String = project) = ProjectCpuReading(id, manager, run, clock, cpu)

    @Test fun oneReadingHasNoRateAndActualVariableIntervalCanExceedOneCore() {
        val series = ProjectCpuSeries(project)
        assertEquals(ProjectCpuStep.Baseline,series.accept(reading(8_000uL,500_000_000uL)))
        assertTrue(series.values.isEmpty())
        assertEquals(ProjectCpuStep.Interval,series.accept(reading(8_500uL,13_000_000_000uL)))
        assertEquals(ProjectCpuInterval(0,500,250.0),series.values.single())
        assertEquals(ProjectCpuStep.Interval,series.accept(reading(9_200uL,13_700_000_000uL)))
        assertEquals(ProjectCpuInterval(500,1200,10.0),series.values.last())
    }

    @Test fun validUnchangedCounterShowsMeasuredIdleNotUnavailable() {
        val series = ProjectCpuSeries(project)
        series.accept(reading(1_500uL,0uL))
        assertEquals(ProjectCpuStep.Interval,series.accept(reading(2_000uL,0uL)))
        assertEquals(0.0,series.values.single().average,0.0)
    }

    @Test fun declinesUnknownOrReplacementRatherThanBridgingAndContinuing() {
        for (bad in listOf(
            reading(6_000uL,300uL,run = "9".repeat(32)),
            reading(6_000uL,300uL,manager = ":1.8"),
            reading(6_000uL,300uL,id = "new"),
            reading(6_000uL,50uL),
            reading(6_000uL,ULong.MAX_VALUE),
            reading(4_999uL,300uL),
            reading(5_501uL,300uL),
            reading(6_901uL,300uL),
        )) {
            val series = ProjectCpuSeries(project)
            series.accept(reading(5_000uL,100uL))
            series.accept(reading(5_500uL,200uL))
            assertTrue(series.values.isNotEmpty())
            assertEquals(ProjectCpuStep.Discontinuity,series.accept(bad))
            assertTrue(series.values.isEmpty())
            assertEquals(ProjectCpuStep.Complete,series.accept(reading(7_000uL,400uL)))
        }
    }

    @Test fun oneMinuteBudgetNeverShowsMoreThanTwelveMeasuredIntervals() {
        val series = ProjectCpuSeries(project)
        for (index in 0 until PROJECT_CPU_MAX_READS) {
            val expected = if (index == 0) ProjectCpuStep.Baseline else ProjectCpuStep.Interval
            assertEquals(expected,series.accept(reading(50_000uL + (index * 500).toULong(),index.toULong())))
        }
        assertEquals(ProjectCpuStep.Complete,series.accept(reading(56_500uL,20uL)))
        assertEquals(12,series.values.size)
        assertEquals(6_000,series.values.last().toCs)
    }

    @Test fun aValidIntervalWhollyPastMinuteEndIsNeverAdded() {
        val series = ProjectCpuSeries(project)
        for (index in 0..11) series.accept(reading((600 + 535 * index).toULong(),index.toULong()))
        assertEquals(5_885,series.values.last().toCs)
        assertEquals(ProjectCpuStep.Complete,series.accept(reading(7_020uL,15uL)))
        assertEquals(5_885,series.values.last().toCs)
    }
}
