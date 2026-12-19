package dev.serverlauncher.data

import uniffi.server_launcher_core.PanelRow

internal fun isCheckedImageId(id: String): Boolean = id.length == 71 && id.startsWith("sha256:") &&
    id.drop(7).all { it in '0'..'9' || it in 'a'..'f' }

/** Select only the existing image-info fields, after verifying the observed full ID again. */
internal fun checkedBuildImageDetails(id: String, rows: List<PanelRow>): List<PanelRow>? {
    if (!isCheckedImageId(id) || rows.singleOrNull { it.id == "Id" }?.subtitle != id) return null
    return listOf("Created", "Os", "Architecture", "Size", "Type")
        .mapNotNull { field -> rows.singleOrNull { it.id == field }?.takeIf { it.subtitle.isNotBlank() } }
        .takeIf { it.isNotEmpty() }
}

/** A dialog, navigation change, pause or focus loss can retire callbacks from a prior job view. */
internal class DockerBuildRecheck {
    enum class Completion { Stale, Retired, Visible }

    private var attempt: Any? = null

    fun begin(ownsView: Boolean): Any? =
        if (ownsView && attempt == null) Any().also { attempt = it } else null

    fun complete(ticket: Any, ownsView: Boolean): Completion {
        if (attempt !== ticket) return Completion.Stale
        retire()
        return if (ownsView) Completion.Visible else Completion.Retired
    }

    fun retire() { attempt = null }
}
