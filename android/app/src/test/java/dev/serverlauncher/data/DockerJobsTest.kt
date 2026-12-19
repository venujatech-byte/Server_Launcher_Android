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
    @Test fun onlyActualNewlinesCanFrameStepRecordsAcrossLiveStreamUpdates() {
        val result = ExecutionOutput("#71 DONE 0.1s", "#1 [stage 1/2] FROM base\r\n#1 CACHED\n#2 [st")
        val job = EngineJob(EngineChange.Build, 1L, result)
        assertEquals("#1 [stage 1/2] FROM base\r\n#1 CACHED\n", job.buildStepTranscript(live = true))
        assertEquals("#71 DONE 0.1s\n#1 [stage 1/2] FROM base\r\n#1 CACHED\n#2 [st", job.combined())
        val next = job.copy(result = result.copy(stderr = result.stderr + "age 2/2] RUN test\n#2 DONE 0.1s\n"))
        assertEquals("#1 [stage 1/2] FROM base\r\n#1 CACHED\n#2 [stage 2/2] RUN test\n#2 DONE 0.1s\n",
            next.buildStepTranscript(live = true))
    }

    @Test fun truncatedWatchAndItsUncertainReceiptNeverPromoteClippedFirstLines() {
        val stdout = "#70 CACHED\n#1 [a 1/2] FROM base\n#1 CACHED\n"
        val stderr = "#71 DONE 0.1s\n#2 [b 1/2] FROM base\n#2 CANCELED\n#3 ER"
        val retained = watchedDockerOutput(DockerProgress(8uL, stdout, stderr, true), ownsObservation = true)
        val job = EngineJob(EngineChange.Build, 1L, retained)
        val trustworthy = "#1 [a 1/2] FROM base\n#1 CACHED\n#2 [b 1/2] FROM base\n#2 CANCELED\n"
        assertEquals(trustworthy, job.buildStepTranscript(live = true))
        assertEquals(trustworthy, job.buildStepTranscript(live = false))
        assertEquals(stdout + stderr, job.combined())
        assertNull(job.result.exitCode)
        val fragments = job.copy(result = ExecutionOutput("#71 DONE 0.1s\n", "#72 CACHED", truncated = true))
        assertEquals("", fragments.buildStepTranscript(live = true))
    }

    @Test fun finalHeadCaptureKeepsTheFirstCompleteRecordButNotAnUnterminatedLastOne() {
        val final = EngineJob(EngineChange.Build, 1L,
            ExecutionOutput(stderr = "#1 [internal] load build definition\n#1 DONE 0.2s\n#2 CACHED",
                exitCode = 0, truncated = true))
        assertEquals("#1 [internal] load build definition\n#1 DONE 0.2s\n", final.buildStepTranscript(live = false))
        assertTrue(final.combined().endsWith("#2 CACHED"))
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

    @Test fun onlySuccessfulReviewedBuildsCanOpenACheckedImage() {
        val tag = "registry.example:5000/team/demo:next"
        val build = EngineJob(EngineChange.Build, 1L, ExecutionOutput(exitCode = 0), reviewedBuildTag = tag)
        assertEquals(tag, build.successfulBuildImageTag)
        for (result in listOf(ExecutionOutput(), ExecutionOutput(exitCode = 1),
            ExecutionOutput(exitCode = 0, issue = "unknown receipt"), ExecutionOutput(exitCode = 0, truncated = true)))
            assertNull(build.copy(result = result).successfulBuildImageTag)
        for (tagWithoutProof in listOf(null, "demo", "registry.example:5000/team/demo", "demo::tag",
            "demo@sha256:" + "a".repeat(64), "sha256:" + "a".repeat(64)))
            assertNull(build.copy(reviewedBuildTag = tagWithoutProof).successfulBuildImageTag)
        assertNull(build.copy(action = EngineChange.Pull).successfulBuildImageTag)
    }

    @Test fun unknownPullKeepsOnlyTheExactExplicitTagChosenInReview() {
        val selected = "registry.example:5000/team/demo:next"
        val pull = EngineJob(EngineChange.Pull, 1L, ExecutionOutput(), reviewedPullTag = selected)
        assertEquals(selected, pull.uncertainImageTag)
        assertNull(pull.copy(result = ExecutionOutput(exitCode = 0)).uncertainImageTag)
        assertNull(pull.copy(result = ExecutionOutput(exitCode = 1)).uncertainImageTag)
        assertNull(pull.copy(action = EngineChange.Load).uncertainImageTag)
        assertEquals("alpine:3.20", explicitReviewedImageTag("alpine:3.20"))
        for (notReviewed in listOf("alpine","registry.example:5000/team/demo","alpine:",
            "repo@sha256:" + "a".repeat(64),"sha256:" + "a".repeat(64),"repo:bad tag","repo::tag","/demo:1\n"))
            assertNull(explicitReviewedImageTag(notReviewed))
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
