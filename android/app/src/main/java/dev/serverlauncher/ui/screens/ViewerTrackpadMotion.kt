package dev.serverlauncher.ui.screens

import kotlin.math.roundToInt

internal data class ViewerPointerPoint(val x: UShort, val y: UShort)

/** Main-thread, single-finger motion. A blocked/latest point is never queued past this gesture. */
internal class ViewerTrackpadMotion(private val width: Int, private val height: Int) {
    class Gesture internal constructor(
        val gainX: Double, val gainY: Double, var x: Double, var y: Double,
    )

    init { require(width in 1..4096 && height in 1..4096) }

    private var anchor = ViewerPointerPoint((width / 2).toUShort(),(height / 2).toUShort())
    private var active: Gesture? = null
    private var lastSentAt: Long? = null

    fun aim(point: ViewerPointerPoint) {
        if (active == null && point.x.toInt() < width && point.y.toInt() < height) anchor = point
    }

    fun begin(padWidth: Int, padHeight: Int): Gesture? {
        active = if (padWidth > 0 && padHeight > 0) Gesture(
            width.toDouble() / padWidth,height.toDouble() / padHeight,anchor.x.toDouble(),anchor.y.toDouble(),
        ) else null
        return active
    }

    fun move(
        gesture: Gesture, dx: Float, dy: Float, nowMs: Long, dispatch: (ViewerPointerPoint) -> Boolean,
    ): ViewerPointerPoint? {
        if (active !== gesture || !dx.isFinite() || !dy.isFinite()) return null
        gesture.x = (gesture.x + dx * gesture.gainX).coerceIn(0.0,width - 1.0)
        gesture.y = (gesture.y + dy * gesture.gainY).coerceIn(0.0,height - 1.0)
        val point = ViewerPointerPoint(gesture.x.roundToInt().toUShort(),gesture.y.roundToInt().toUShort())
        if (point == anchor || lastSentAt?.let { nowMs - it < 34L } == true || !dispatch(point)) return null
        anchor = point
        lastSentAt = nowMs
        return point
    }

    fun end(gesture: Gesture? = active) { if (active === gesture) active = null }
}
