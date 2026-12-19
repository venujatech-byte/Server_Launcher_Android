package dev.serverlauncher.data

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
