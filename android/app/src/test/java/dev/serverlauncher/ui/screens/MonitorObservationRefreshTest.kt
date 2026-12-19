package dev.serverlauncher.ui.screens

import dev.serverlauncher.data.MAX_MONITOR_SAMPLES
import org.junit.Assert.*
import org.junit.Test

class MonitorObservationRefreshTest {
    @Test fun explicitRefreshAfterChoosingManualIsOneShot() {
        val state = MonitorObservation(firstRead = false)
        state.request(5)
        state.request(0,run = false)
        assertFalse(state.requested)
        assertEquals(0,state.remaining)
        state.refreshNow()
        assertEquals(0,state.seconds)
        assertEquals(1,state.remaining)
        state.beginRead()
        assertEquals(0,state.remaining)
        state.finish()
        assertFalse(state.requested)
        assertFalse(state.busy)
    }

    @Test fun manualRefreshAcceleratesLiveReadWithoutAddingToItsBudget() {
        val state = MonitorObservation(firstRead = false)
        for (interval in listOf(5,10,30)) {
            state.request(interval)
            repeat(2) { state.beginRead(); state.busy = false }
            val before = state.revision
            state.refreshNow()
            assertEquals(before + 1,state.revision)
            assertEquals(interval,state.seconds)
            assertEquals(MAX_MONITOR_SAMPLES - 2,state.remaining)
            assertTrue(state.requested)
            state.beginRead()
            assertEquals(MAX_MONITOR_SAMPLES - 3,state.remaining)
            state.finish()
        }
    }

    @Test fun staleHeaderTapCannotRestartWhileTheSameRoundIsReading() {
        val state = MonitorObservation(firstRead = true)
        state.beginRead()
        val before = state.revision
        state.refreshNow()
        assertEquals(before,state.revision)
        assertEquals(0,state.remaining)
        assertTrue(state.busy)
    }
}
