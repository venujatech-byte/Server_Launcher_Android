package dev.serverlauncher.data

import uniffi.server_launcher_core.DockerProgress
import uniffi.server_launcher_core.DockerStep

internal data class EngineJob(
    val action: EngineChange, val finished: Long, val result: ExecutionOutput, val reviewedBuildTag: String? = null,
    val reviewedPullTag: String? = null,
) {
    val uncertainImageTag get() = if (result.exitCode != null) null else when (action) {
        EngineChange.Build -> reviewedBuildTag
        EngineChange.Pull -> reviewedPullTag?.let(::explicitReviewedImageTag)
        else -> null
    }
    val successfulBuildImageTag get() = if (action == EngineChange.Build && result.exitCode == 0L &&
        result.issue == null && !result.truncated) reviewedBuildTag?.let(::explicitReviewedImageTag) else null

    val length get() = result.stdout.length + result.stderr.length
    fun combined(): String = when {
        result.stdout.isEmpty() -> result.stderr
        result.stderr.isEmpty() -> result.stdout
        result.stdout.endsWith('\n') -> result.stdout + result.stderr
        else -> result.stdout + "\n" + result.stderr
    }
}

/** Parse only records whose line boundaries were actually captured. Raw and export keep the fragments. */
internal fun EngineJob.buildStepTranscript(live: Boolean): String = buildString {
    // The watch retains tails; the finished native execution retains prefixes.
    // An uncertain receipt may be a retained watch, and the shared truncation
    // bit cannot tell us which stream lost its start. Prefer undercounting.
    val mayStartMidLine = result.truncated && (live || result.exitCode == null)
    fun appendCompleteLines(stream: String) {
        val end = stream.lastIndexOf('\n')
        val start = if (mayStartMidLine) stream.indexOf('\n') + 1 else 0
        if (end >= start) append(stream, start, end + 1)
    }
    appendCompleteLines(result.stdout)
    appendCompleteLines(result.stderr)
}

/**
 * Reconciliation only knows explicit tags; never infer :latest or pass an image ID to the inspector.
 * The native plan and native inspector still independently validate the exact repository grammar.
 */
internal fun explicitReviewedImageTag(text: String): String? {
    if (text.length !in 3..384 || text.startsWith('/') || "//" in text ||
        text.any { !(it.isAsciiLetterOrDigit() || it in "./_:-") }) return null
    val nameAndTag = text.substringAfterLast('/')
    val name = nameAndTag.substringBefore(':', "")
    val tag = nameAndTag.substringAfter(':', "")
    if (name.isEmpty() || tag.length !in 1..128 || !tag.first().isAsciiLetterOrDigit() && tag.first() != '_' ||
        tag.any { !(it.isAsciiLetterOrDigit() || it in "_.-") }) return null
    // A hex SHA-256 identifier can be resolved as an image ID rather than a repository tag.
    if (name.equals("sha256", true) && '/' !in text && tag.length == 64 &&
        tag.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
    return text
}

private fun Char.isAsciiLetterOrDigit() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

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
