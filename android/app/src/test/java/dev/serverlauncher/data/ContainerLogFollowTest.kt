package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.PanelRow

class ContainerLogFollowTest {
    private val initial = listOf(
        PanelRow("0","old stdout","","","stdout"),
        PanelRow("1","old error","","","stderr")
    )
    private val next = initial + listOf(
        PanelRow("2","latest error","","","stderr"),
        PanelRow("3","latest stdout","","","stdout")
    )

    @Test fun pausedSnapshotNeverMovesEvenIfAReadFinishesOrFails() {
        val follow = ContainerLogFollow().resume()
        assertTrue(follow.enabled)
        val paused = follow.pause(initial)
        assertFalse(paused.enabled)
        assertTrue(paused.paused)
        assertEquals("ContainerLogFollow",paused.toString())
        assertSame(initial,paused.shown(next))
        assertSame(initial,paused.shown(null))
        assertSame(paused,paused.pause(next))
    }

    @Test fun filtersReadTheHeldSnapshotAndResumeOnlyShowsLatestMatchingRow() {
        val paused = ContainerLogFollow().resume().pause(initial)
        fun errors(state: ContainerLogFollow) = matchingRows(state.shown(next).orEmpty(),"error",true)
        assertEquals("old error",errors(paused).last().title)
        val resumed = paused.resume()
        assertFalse(resumed.paused)
        assertEquals("latest error",errors(resumed).last().title)
        assertEquals("latest stdout",resumed.shown(next)?.last()?.title)
    }

    @Test fun explicitRefreshDropsHeldDataButDoesNotEnableFollowing() {
        val paused = ContainerLogFollow().resume().pause(initial)
        val refreshed = paused.refresh()
        assertFalse(refreshed.enabled)
        assertFalse(refreshed.paused)
        assertNull(refreshed.shown(null))
        assertSame(next,refreshed.shown(next))
        assertTrue(paused.resume().refresh().enabled)
    }

    @Test fun exportFreezesOnlyTheMatchingPausedRowsAndEscapesControlCharacters() {
        val held = initial + PanelRow("escape","old error\r", "time", "", "stderr")
        val paused = ContainerLogFollow().resume().pause(held)
        val snapshot = displayedContainerLog(matchingRows(paused.shown(next).orEmpty(),"old error",true))
        assertEquals(" [stderr] old error\ntime [stderr] old error\\u000d", snapshot)
        assertEquals(" [stderr] latest error",
            displayedContainerLog(matchingRows(paused.resume().shown(next).orEmpty(),"latest error",true)))
        assertEquals("", displayedContainerLog(emptyList()))
    }
}
