package dev.serverlauncher.data

// curl supplies a fixed ten-byte trailer; never treat an incomplete body as a complete preview.
private val httpTrailer = Regex("\\nHTTP ([1-5][0-9]{2})\\n\\z")

internal fun ExecutionOutput.projectPreview(): ExecutionOutput {
    if (exitCode == null) return this
    val limit = 65536 + 10
    val clipped = truncated || exitCode == 63L || stdout.length > limit || stdout.toByteArray().size > limit
    val problem = when {
        clipped -> "The response exceeded the 64 KiB preview limit."
        exitCode == 28L -> "The HTTP request timed out. The host may have received it."
        exitCode == 127L -> "The host needs Bash, head and curl 7.76 or newer."
        // curl writes its status trailer even when the transfer is incomplete.
        // --fail-with-body preserves completed HTTP errors with exit 22.
        exitCode != 0L && exitCode != 22L -> "The host could not finish the response."
        '\u0000' in stdout || '\ufffd' in stdout -> "Not a UTF-8 text response."
        else -> null
    }
    if (problem != null) return copy(stdout = "", truncated = clipped, issue = problem)
    val status = httpTrailer.find(stdout)?.groupValues?.get(1)
        ?: return copy(stdout = "", issue = "No complete HTTP response. Check the project and host tools.")
    return copy(stdout = "HTTP $status\n\n" + stdout.dropLast(10),
        issue = if (status.startsWith('3')) "Redirects are not followed." else issue)
}
