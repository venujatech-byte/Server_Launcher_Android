package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class DockerBuildRawFollowTest {
    private fun sample(out: String, err: String, clipped: Boolean = false) =
        EngineJob(EngineChange.Build, 1L, ExecutionOutput(out, err, truncated = clipped))

    @Test fun pauseKeepsExactDisplayedStreamsAndMetadataUntilExplicitResume() {
        val held = sample("output", "error", clipped = true)
        val newer = sample("more output", "new error")
        val live = DockerBuildRawFollow()
        assertTrue(live.enabled)
        assertSame(newer, live.shown(newer))
        val paused = live.pause(held)
        assertFalse(paused.enabled)
        assertSame(held, paused.shown(newer))
        assertEquals("output\nerror", paused.shown(newer).combined())
        assertTrue(paused.shown(newer).result.truncated)
        assertSame(paused, paused.pause(newer)) // A second drag must not replace the displayed snapshot.
        val resumed = paused.resume()
        assertTrue(resumed.enabled)
        assertSame(newer, resumed.shown(newer))
    }

    @Test fun pauseCanRetainAnEmptySnapshotAndASeparateVisitDoesNotInheritIt() {
        val empty = sample("", "")
        val later = sample("late output", "")
        assertSame(empty, DockerBuildRawFollow().pause(empty).shown(later))
        assertSame(later, DockerBuildRawFollow().shown(later))
    }
}
