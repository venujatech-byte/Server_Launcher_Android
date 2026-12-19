package dev.serverlauncher.data

import uniffi.server_launcher_core.DockerProgress
import uniffi.server_launcher_core.DockerStep

internal data class EngineJob(
    val action: EngineChange, val finished: Long, val result: ExecutionOutput, val reviewedBuildTag: String? = null,
) {
    val uncertainBuildTag get() = reviewedBuildTag.takeIf { action == EngineChange.Build && result.exitCode == null }
    val length get() = result.stdout.length + result.stderr.length
    fun combined(): String = when {
        result.stdout.isEmpty() -> result.stderr
        result.stderr.isEmpty() -> result.stdout
        result.stdout.endsWith('\n') -> result.stdout + result.stderr
        else -> result.stdout + "\n" + result.stderr
    }
}

/** A progress snapshot can become a partial receipt, never proof of exit or cancellation. */
internal fun watchedDockerOutput(snapshot: DockerProgress?, ownsObservation: Boolean): ExecutionOutput {
    if (!ownsObservation || snapshot == null || snapshot.revision == 0uL) return ExecutionOutput()
    return ExecutionOutput(snapshot.stdout, snapshot.stderr, truncated = snapshot.truncated)
}

internal fun List<EngineJob>.addResult(job: EngineJob): List<EngineJob> = buildList {
    var chars = job.length
    add(job)
    for (earlier in this@addResult) {
        chars += earlier.length
        if (size >= 8 || chars > 4_194_304) break
        add(earlier)
    }
}

internal data class StepCounts(val done: Int, val cached: Int, val failed: Int, val total: Int) {
    val completed get() = done + cached
    val unfinished get() = total - completed - failed
}

internal fun summarizeSteps(steps: List<DockerStep>): StepCounts {
    val counts = steps.groupingBy { it.state }.eachCount()
    return StepCounts(counts["Done"] ?: 0, counts["Cached"] ?: 0, counts["Failed"] ?: 0,
        steps.size - (counts["Log"] ?: 0) - (counts["Skipped"] ?: 0))
}
