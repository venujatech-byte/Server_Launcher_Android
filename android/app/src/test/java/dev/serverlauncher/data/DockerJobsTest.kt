package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.DockerProgress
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
        assertEquals("fixture:v1", job.uncertainImageTag)
        assertNull(job.copy(result = ExecutionOutput(exitCode = 0)).uncertainImageTag)
        assertNull(job.copy(result = ExecutionOutput(exitCode = 1)).uncertainImageTag)
        assertNull(job.copy(action = EngineChange.Pull).uncertainImageTag)
        assertNull(job.copy(reviewedBuildTag = null).uncertainImageTag)
    }

    @Test fun unknownPullKeepsOnlyTheExactExplicitTagChosenInReview() {
        val selected = "registry.example:5000/team/demo:next"
        val pull = EngineJob(EngineChange.Pull, 1L, ExecutionOutput(), reviewedPullTag = selected)
        assertEquals(selected, pull.uncertainImageTag)
        assertNull(pull.copy(result = ExecutionOutput(exitCode = 0)).uncertainImageTag)
        assertNull(pull.copy(result = ExecutionOutput(exitCode = 1)).uncertainImageTag)
        assertNull(pull.copy(action = EngineChange.Load).uncertainImageTag)
        assertEquals("alpine:3.20", explicitReviewedPullTag("alpine:3.20"))
        for (notReviewed in listOf("alpine","registry.example:5000/team/demo","alpine:",
            "repo@sha256:" + "a".repeat(64),"sha256:" + "a".repeat(64),"repo:bad tag","repo::tag","/demo:1\n"))
            assertNull(explicitReviewedPullTag(notReviewed))
        assertNull(pull.copy(reviewedPullTag = "alpine").uncertainImageTag)
    }

    @Test fun stoppingAnOwnedWatchPreservesOnlyItsBoundedOutputAndCannotClaimAnExit() {
        val observed = DockerProgress(2uL, "already captured", "warning", true)
        val result = watchedDockerOutput(observed, ownsObservation = true)
        observed.stdout = "mutated after stopping"
        assertEquals(ExecutionOutput("already captured", "warning", truncated = true), result)
        val job = EngineJob(EngineChange.Build, 1L, result)
        assertEquals("already captured\nwarning", job.combined())
        assertEquals(ActivityResultCode.Warning, result.outcome)
        assertNull(result.exitCode)
        assertEquals(ExecutionOutput(), watchedDockerOutput(observed, false))
        assertEquals(ExecutionOutput(), watchedDockerOutput(DockerProgress(0uL, "unexpected", "", false), true))
        assertEquals(ExecutionOutput(), watchedDockerOutput(null, true))
    }

    @Test fun aLateFinalResultAndAStoppedWatchCannotBothClaimTheReceipt() {
        val gate = ReviewGate(100L)
        assertTrue(gate.admit(101L, current = true))
        val retained = watchedDockerOutput(DockerProgress(4uL,"partial", "",false), true)
        gate.retire()
        assertTrue(gate.finish())
        assertNull(retained.exitCode)
        assertFalse(gate.finish())
        assertFalse(gate.admit(102L, current = true))
    }
}
