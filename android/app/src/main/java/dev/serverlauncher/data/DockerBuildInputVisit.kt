package dev.serverlauncher.data

private val folderSegment = Regex("[\\p{L}\\p{N}._-]+")

/** UI eligibility only; the native reader still checks trust, paths and descriptors independently. */
internal fun buildFilesFolder(text: String): String? =
    text.takeIf { it.reviewedUtf8Size() in 1..512 && it.split('/').all { part ->
        part != "." && part != ".." && !part.startsWith('-') && folderSegment.matches(part)
    } }

/** Ownership of one preview route, not approval to use this folder for a Build. */
internal class DockerBuildInputVisit(
    val folder: String, private val draft: Any, private val workspace: String,
    private val owner: Any, val lease: Long,
) {
    fun owns(candidate: Any, workspace: String, owner: Any?, leaseCurrent: Boolean): Boolean =
        draft === candidate && this.workspace == workspace && this.owner === owner && leaseCurrent
}
