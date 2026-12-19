package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.DockerStep

class DockerJobsTest {
    private fun step(state: String) = DockerStep("1", "title", "group", "", state, "", "output")

    @Test fun excludesMetadataAndSkippedVerticesWithoutPromotingIncompleteSteps() {
        val stages = listOf("Done", "Done", "Done", "Done", "Cached", "Cached", "Running", "Incomplete", "Log", "Skipped")
        val counts = summarizeSteps(stages.map(::step))
        assertEquals(8, counts.total)
        assertEquals(6, counts.completed)
        assertEquals(2, counts.unfinished)
        assertEquals(0, counts.failed)
        assertEquals(StepCounts(0, 0, 0, 0), summarizeSteps(listOf(step("Skipped"), step("Log"))))
    }
    @Test fun retainsBothCapturedStreamsAndCapsHistory() {
        val job = EngineJob(EngineChange.Build, 1L, ExecutionOutput("one", "two"))
        assertEquals("one\ntwo", job.combined())
        assertEquals("one\ntwo", job.copy(result = ExecutionOutput("one\n", "two")).combined())
        assertEquals(8, List(12) { job }.addResult(job).size)
        val big = job.copy(result = ExecutionOutput("x".repeat(2_097_152)))
        assertEquals(2, List(10) { big }.addResult(big).size)
    }

    @Test fun recheckUsesOnlyTheApprovedTagOnAnUnknownOrdinaryBuild() {
        val job = EngineJob(EngineChange.Build, 1L, ExecutionOutput(), "fixture:v1")
        assertEquals("fixture:v1", job.uncertainBuildTag)
        assertNull(job.copy(result = ExecutionOutput(exitCode = 0)).uncertainBuildTag)
        assertNull(job.copy(result = ExecutionOutput(exitCode = 1)).uncertainBuildTag)
        assertNull(job.copy(action = EngineChange.Pull).uncertainBuildTag)
        assertNull(job.copy(reviewedBuildTag = null).uncertainBuildTag)
    }
}
