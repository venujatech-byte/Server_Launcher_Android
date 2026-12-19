package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class DockerBuildsTest {
    private fun build(time: Long, code: Long?, name: String, issue: String? = null) =
        EngineJob(EngineChange.Build, time, ExecutionOutput(exitCode = code, issue = issue), name)

    @Test fun onlyBuildReceiptsFromCurrentSessionAppearInTheirExistingOrder() {
        val succeeded = build(1, 0, "demo:passed")
        val failed = build(2, 7, "demo:failed")
        val pull = build(3, 0, "demo:pull").copy(action = EngineChange.Pull)
        val unknown = build(4, null, "demo:unknown")
        val history = listOf(unknown, pull, failed, succeeded)
        val shown = buildReceipts(true, history)
        assertEquals(listOf(unknown, failed, succeeded), shown)
        assertSame(unknown, shown.first())
        assertNull(pull.buildOutcome)
        assertTrue(buildReceipts(false, history).isEmpty())
        assertTrue(buildReceipts(false, history, DockerBuildOutcome.Succeeded).isEmpty())
    }

    @Test fun unknownOutcomesAreNeverPromotedEvenWithAnImageTagOrAnUncertainExit() {
        val void = build(3, null, "tag:existing")
        val warning = build(2, 0, "tag:same", "Unconfirmed receipt")
        val done = build(1, 0, "tag:same")
        val history = listOf(void, warning, done)
        assertEquals(listOf(void, warning), buildReceipts(true, history, DockerBuildOutcome.Unknown))
        assertEquals(listOf(done), buildReceipts(true, history, DockerBuildOutcome.Succeeded))
        assertTrue(buildReceipts(true, history, DockerBuildOutcome.Failed).isEmpty())
    }
}
