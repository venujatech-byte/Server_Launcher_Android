package dev.serverlauncher.ui.screens

import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Job

/** State belongs only to the current foreground canvas, never to the profile or the clipboard. */
internal class ViewerScroll(private val display: ViewerFrame) {
    private data class Target(val x: UShort, val y: UShort, val panX: Int, val panY: Int)
    private var target by mutableStateOf<Target?>(null)
    private var canvas = IntSize.Zero
    private var origin = Offset.Unspecified
    private var pending: Job? = null
    var choosing by mutableStateOf(false)
        private set
    val hasTarget get() = target != null

    fun choose() {
        val start = !choosing
        clear()
        choosing = start
    }

    fun layout(size: IntSize, position: Offset) {
        if (canvas == size && origin == position) return
        canvas = size
        origin = position
        clear()
    }

    fun place(x: UShort, y: UShort, size: IntSize, panX: Int, panY: Int) {
        if (!choosing || canvas != size || x.toInt() >= display.width || y.toInt() >= display.height) return
        target = Target(x,y,panX,panY)
        choosing = false
    }

    fun ready(panX: Int, panY: Int) = target?.let { it.panX == panX && it.panY == panY } == true

    fun originChanged(panX: Int, panY: Int) {
        if (target != null && !ready(panX,panY)) clear()
    }

    fun send(run: ViewerRun, panX: Int, panY: Int, up: Boolean) {
        val point = target ?: return
        if (!ready(panX,panY) || pending?.isActive == true) return
        run.scroll(display,point.x,point.y,up)?.let { pending = it }
    }

    fun clear() {
        choosing = false
        target = null
        pending?.cancel()
        pending = null
    }
}
