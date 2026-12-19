package dev.serverlauncher.data

// curl supplies a fixed ten-byte trailer; never treat an incomplete body as a complete preview.
private val httpTrailer = Regex("\\nHTTP ([1-5][0-9]{2})\\n\\z")

internal enum class ProjectPreviewIssue {
    Unconfirmed, Limit, Timeout, HostTools, Transfer, NotText, MissingStatus, Redirect,
}

internal data class ProjectSnapshot(
    val status: Int? = null, val body: String = "", val issue: ProjectPreviewIssue? = null,
)

internal fun ExecutionOutput.projectPreview(): ProjectSnapshot {
    if (exitCode == null) return ProjectSnapshot(issue = ProjectPreviewIssue.Unconfirmed)
    val limit = 65536 + 10
    val clipped = truncated || exitCode == 63L || stdout.length > limit || stdout.toByteArray().size > limit
    val problem = when {
        clipped -> ProjectPreviewIssue.Limit
        exitCode == 28L -> ProjectPreviewIssue.Timeout
        exitCode == 127L -> ProjectPreviewIssue.HostTools
        // curl writes its status trailer even when the transfer is incomplete.
        // --fail-with-body preserves completed HTTP errors with exit 22.
        exitCode != 0L && exitCode != 22L -> ProjectPreviewIssue.Transfer
        '\u0000' in stdout || '\ufffd' in stdout -> ProjectPreviewIssue.NotText
        else -> null
    }
    if (problem != null) return ProjectSnapshot(issue = problem)
    val trailer = httpTrailer.find(stdout)
        ?: return ProjectSnapshot(issue = ProjectPreviewIssue.MissingStatus)
    val status = trailer.groupValues[1].toInt()
    return ProjectSnapshot(status,stdout.substring(0,trailer.range.first),
        ProjectPreviewIssue.Redirect.takeIf { status in 300..399 })
}
