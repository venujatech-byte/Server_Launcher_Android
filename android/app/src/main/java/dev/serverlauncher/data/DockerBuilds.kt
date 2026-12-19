package dev.serverlauncher.data

internal enum class DockerBuildOutcome { Succeeded, Failed, Unknown }

internal val EngineJob.buildOutcome: DockerBuildOutcome?
    get() = if (action != EngineChange.Build) null else when {
        result.issue != null || result.exitCode == null -> DockerBuildOutcome.Unknown
        result.exitCode == 0L -> DockerBuildOutcome.Succeeded
        else -> DockerBuildOutcome.Failed
    }

/** Keep existing receipt identity and order. This is not daemon or persistent build history. */
internal fun buildReceipts(
    currentSession: Boolean, jobs: List<EngineJob>, filter: DockerBuildOutcome? = null,
): List<EngineJob> {
    if (!currentSession) return emptyList()
    return jobs.filter { job -> job.buildOutcome?.let { filter == null || it == filter } == true }
}
