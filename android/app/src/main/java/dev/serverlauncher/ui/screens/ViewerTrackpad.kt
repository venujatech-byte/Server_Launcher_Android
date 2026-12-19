package dev.serverlauncher.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.ui.theme.*

private class PadLayout(val size: IntSize, val position: Offset)

@Composable
internal fun ViewerTrackpad(
    motion: ViewerTrackpadMotion, visit: ViewerBasicInputVisit, foreground: () -> Boolean,
    dispatch: (ViewerPointerPoint) -> Boolean, moved: (ViewerPointerPoint) -> Unit,
) {
    var layout by remember(motion,visit) { mutableStateOf<PadLayout?>(null) }
    val presented = layout
    val label = s(R.string.viewer_trackpad_label)
    Box(Modifier.fillMaxWidth().height(80.dp)
        .background(SurfaceColor,RoundedCornerShape(14.dp))
        .semantics { contentDescription = label }
        .onGloballyPositioned { coordinates ->
            val position = coordinates.positionInWindow()
            if (layout?.size != coordinates.size || layout?.position != position) {
                motion.end()
                layout = PadLayout(coordinates.size,position)
            }
        }
        .pointerInput(motion,visit,presented) {
            val bounds = presented ?: return@pointerInput
            fun available() = layout === bounds && visit.admits(foreground)
            awaitEachGesture {
                val first = awaitFirstDown()
                if (!available()) return@awaitEachGesture
                var overSlop = Offset.Zero
                val slop = awaitTouchSlopOrCancellation(first.id) { change, over ->
                    if (change.id == first.id && currentEvent.changes.count { it.pressed } == 1 && available()) {
                        overSlop = over
                        change.consume()
                    }
                } ?: return@awaitEachGesture
                if (slop.id != first.id || currentEvent.changes.count { it.pressed } != 1 || !available()) {
                    return@awaitEachGesture
                }
                val gesture = motion.begin(bounds.size.width,bounds.size.height) ?: return@awaitEachGesture
                fun move(delta: Offset) {
                    if (delta != Offset.Zero && available()) motion.move(
                        gesture,delta.x,delta.y,SystemClock.elapsedRealtime(),dispatch,
                    )?.let(moved)
                }
                try {
                    move(overSlop)
                    while (available()) {
                        val event = awaitPointerEvent()
                        val finger = event.changes.firstOrNull { it.id == first.id } ?: break
                        if (!finger.pressed || finger.isConsumed || event.changes.count { it.pressed } != 1) break
                        val delta = finger.positionChange()
                        if (delta == Offset.Zero) continue
                        finger.consume()
                        move(delta)
                    }
                } finally { motion.end(gesture) }
            }
        },contentAlignment = Alignment.Center) {
        Text(s(R.string.viewer_trackpad_hint),Modifier.padding(8.dp),style = Body,color = Ink)
    }
}
