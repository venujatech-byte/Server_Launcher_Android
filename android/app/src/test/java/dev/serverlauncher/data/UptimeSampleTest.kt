package dev.serverlauncher.data

import dev.serverlauncher.data.UptimeSample.Reading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UptimeSampleTest {
    @Test fun advancesAtTheHostMinuteNotOneMinuteAfterSampling() {
        val sample = requireNotNull(UptimeSample.accepted(59uL, 10_000L))
        assertEquals(Reading(59L, 1_000L), sample.reading(10_000L))
        assertEquals(Reading(59L, 1L), sample.reading(10_999L))
        assertEquals(Reading(60L, 60_000L), sample.reading(11_000L))
        assertEquals(Reading(131L, 48_955L), sample.reading(82_045L))
    }

    @Test fun displaySwitchesToHourlyTicksOnlyAfterTheDayBoundary() {
        val sample = requireNotNull(UptimeSample.accepted(86_399uL, 17_000L))
        assertEquals(Reading(86_399L, 1_000L), sample.reading(17_000L))
        assertEquals(Reading(86_400L, 3_600_000L), sample.reading(18_000L))
        assertEquals(Reading(89_999L, 1L), sample.reading(3_617_999L))
        assertEquals(Reading(90_000L, 3_600_000L), sample.reading(3_618_000L))
    }

    @Test fun missingAndOutOfRangeSamplesDoNotBecomeZero() {
        assertNull(UptimeSample.accepted(null, 10L))
        assertNull(UptimeSample.accepted(ULong.MAX_VALUE, 10L))
        assertNull(UptimeSample.accepted(120uL, -1L))
        assertEquals(Reading(0L, 60_000L), requireNotNull(UptimeSample.accepted(0uL, 10L)).reading(10L))
    }

    @Test fun regressedClockPreservesSnapshotAndOverflowStopsScheduling() {
        val sample = requireNotNull(UptimeSample.accepted(120uL, 10L))
        assertEquals(Reading(120L, null), sample.reading(9L))
        assertTrue(requireNotNull(sample.reading(Long.MAX_VALUE).nextUpdateInMs) in 1L..3_600_000L)
        val almostMax = requireNotNull(UptimeSample.accepted(Long.MAX_VALUE.toULong() - 1uL, 10L))
        assertEquals(Reading(Long.MAX_VALUE, null), almostMax.reading(1_010L))
    }
}
