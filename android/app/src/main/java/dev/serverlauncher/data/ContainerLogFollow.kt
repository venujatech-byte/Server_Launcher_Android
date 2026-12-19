package dev.serverlauncher.data

import uniffi.server_launcher_core.PanelRow

/** One visit may hold its already shown snapshot; never append or synthesize log rows. */
internal data class ContainerLogFollow(
    val enabled: Boolean = false,
    private val held: List<PanelRow>? = null,
) {
    override fun toString() = "ContainerLogFollow" // Never include held container logs in diagnostics.

    val paused get() = held != null

    fun shown(latest: List<PanelRow>?): List<PanelRow>? = held ?: latest

    fun pause(shown: List<PanelRow>?): ContainerLogFollow =
        if (enabled) ContainerLogFollow(held = shown) else this

    fun resume() = ContainerLogFollow(enabled = true)

    fun refresh() = copy(held = null)
}
