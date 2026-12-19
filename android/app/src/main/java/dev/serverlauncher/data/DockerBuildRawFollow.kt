package dev.serverlauncher.data

/** A pause holds only the exact bounded result already on screen, including its truncation flag. */
internal class DockerBuildRawFollow(private val held: EngineJob? = null) {
    val enabled: Boolean get() = held == null

    fun shown(latest: EngineJob): EngineJob = held ?: latest

    fun pause(displayed: EngineJob): DockerBuildRawFollow =
        if (enabled) DockerBuildRawFollow(displayed) else this

    fun resume(): DockerBuildRawFollow = if (enabled) this else DockerBuildRawFollow()
}
