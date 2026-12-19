package dev.serverlauncher.ui.screens

import kotlin.math.roundToInt

/** Main-thread identity for one presentation of the same already-open remote frame. */
internal class ViewerDisplayVisit(val expanded: Boolean = false) {
    fun admitsControls(from: ViewerDisplayVisit) = this === from && !expanded

    // After going back, callbacks from the old compact view must still be rejected.
    fun switchFrom(from: ViewerDisplayVisit) = if (this === from) ViewerDisplayVisit(!expanded) else this
}

internal data class ViewerFit(val width: Int, val height: Int)

internal fun fitViewerFrame(width: Int, height: Int, frameWidth: Int, frameHeight: Int): ViewerFit? {
    if (width < 1 || height < 1 || frameWidth < 1 || frameHeight < 1) return null
    val scale = minOf(width.toDouble() / frameWidth,height.toDouble() / frameHeight)
    return ViewerFit((frameWidth * scale).roundToInt().coerceIn(1,width),
        (frameHeight * scale).roundToInt().coerceIn(1,height))
}
