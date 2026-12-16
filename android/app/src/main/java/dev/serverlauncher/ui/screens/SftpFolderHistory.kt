package dev.serverlauncher.ui.screens

import androidx.compose.runtime.*

/** Canonical paths from successful listings only. One instance per foreground remote pane and SSH owner. */
internal class SftpFolderHistory {
    private class Position(val paths: List<String> = emptyList(), val index: Int = -1) {
        val current get() = paths.getOrNull(index)
        val epoch = Any()
    }

    enum class Result { Listed, Changed, Stale }
    class Visit(val path: String, val current: () -> Boolean, val finish: (String) -> Result)

    private var position by mutableStateOf<Position?>(Position())
    fun clear() { if (position != null) position = Position() }
    fun retire() { position = null }

    fun browse(path: String, displayed: String?): Visit? {
        val before = position ?: return null
        val epoch = before.epoch
        val tracked = displayed != null && displayed == before.current
        return Visit(path,{ position?.epoch === epoch }) { canonical ->
            val at = position
            if (at == null || at.epoch !== epoch) Result.Stale
            else {
                position = if (tracked && canonical == at.current) Position(at.paths,at.index)
                else {
                    val prefix = if (tracked) at.paths.take(at.index + 1) else emptyList()
                    val paths = (prefix + canonical).takeLast(16)
                    Position(paths,paths.lastIndex)
                }
                Result.Listed
            }
        }
    }

    private fun Position.target(displayed: String, forward: Boolean): Int? =
        (index + if (forward) 1 else -1).takeIf { displayed == current && it in paths.indices }

    fun hasStep(displayed: String, forward: Boolean) = position?.target(displayed,forward) != null

    fun step(displayed: String, forward: Boolean): Visit? {
        val before = position ?: return null
        val next = before.target(displayed,forward) ?: return null
        val path = before.paths[next]
        val epoch = before.epoch
        return Visit(path,{ position?.epoch === epoch }) { canonical ->
            val at = position
            when {
                at == null || at.epoch !== epoch -> Result.Stale
                canonical != path -> Result.Changed
                else -> {
                    position = Position(at.paths,next)
                    Result.Listed
                }
            }
        }
    }
}
