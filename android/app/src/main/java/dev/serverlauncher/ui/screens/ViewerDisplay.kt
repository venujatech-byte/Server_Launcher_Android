package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.ui.theme.*
import kotlin.math.roundToInt

internal fun viewerAxis(value: Float, pixels: Int, remote: Int): UShort? =
    if (!value.isFinite() || value < 0f || value >= pixels || remote !in 1..4096) null
    else (value.toDouble() * remote / pixels).toInt().toUShort()

private class ViewerKeyReview(val paste: ViewerPasteReceipt?)

private val keys = listOf(
    "Esc" to 0xff1bu, "Tab" to 0xff09u, "Enter" to 0xff0du, "⌫" to 0xff08u,
    "←" to 0xff51u, "↑" to 0xff52u, "→" to 0xff53u, "↓" to 0xff54u, "Del" to 0xffffu,
)

@Composable
internal fun ColumnScope.ViewerDisplay(
    run: ViewerRun, frame: ViewerFrame, label: String, account: String, review: (() -> Unit)? = null,
    activeCanvas: () -> Boolean, expand: (() -> Unit)? = null,
) {
    var zoom by remember { mutableIntStateOf(1) }
    var typing by remember(run,frame) { mutableStateOf(false) }
    val clip = rememberViewerClipboard(run,frame)
    val images = rememberViewerImages(run,frame)
    if (images != null && (images.reviewing || images.bitmap != null)) {
        ViewerImageReview(images,account,run.port)
        return
    }
    if (clip?.showing == true) {
        ViewerClipboardPanel(clip,account,run.port)
        return
    }
    val transferring = clip?.busy == true || images?.busy == true
    if (typing) {
        ViewerTextPrompt(run,account) { typing = false }
        return
    }
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val window = LocalWindowInfo.current
    var keyReview by remember(run,frame) { mutableStateOf<ViewerKeyReview?>(null) }
    val horizontal = key(zoom) { rememberScrollState() }
    val vertical = key(zoom) { rememberScrollState() }
    val scroll = remember(run,frame,view,lifecycle,zoom) { ViewerScroll(frame) }
    var basicVisit by remember(scroll,view) { mutableStateOf(ViewerBasicInputVisit()) }
    val admittedVisit = basicVisit
    val motion = remember(run,frame) { ViewerTrackpadMotion(frame.width,frame.height) }
    var trackpadOpen by remember(run,frame) { mutableStateOf(false) }
    var requestedPoint by remember(run,frame) { mutableStateOf<ViewerPointerPoint?>(null) }
    fun retireBasicVisit() {
        basicVisit.retire()
        motion.end()
        requestedPoint = null
        basicVisit = ViewerBasicInputVisit()
    }
    // Ordinary taps/keys can still help a user copy text remotely while an
    // approved clipboard request waits. They never outlive the current canvas focus.
    fun foregroundControl() = admittedVisit.admits {
        activeCanvas() && run.interactive && keyReview == null && !typing && clip?.showing != true &&
            images?.reviewing != true && images?.bitmap == null && view.isAttachedToWindow &&
            view.hasWindowFocus() && window.isWindowFocused &&
            lifecycle.currentState == Lifecycle.State.RESUMED && run.owns(frame)
    }
    fun basicInputAllowed() = !trackpadOpen && !run.inputBusy && foregroundControl()
    fun padAllowed() = trackpadOpen && foregroundControl() && clip?.busy != true && images?.busy != true
    val blocked by rememberUpdatedState(transferring)
    fun keysAllowed() = !trackpadOpen && !run.inputBusy && foregroundControl() &&
        clip?.busy != true && images?.busy != true
    fun wheelAllowed() = !trackpadOpen && !blocked && !run.inputBusy && foregroundControl()
    if (run.interactive) {
        DisposableEffect(scroll,view) {
            val observer = view.viewTreeObserver
            val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
                if (!focused) {
                    retireBasicVisit()
                    scroll.clear()
                    trackpadOpen = false
                    keyReview = null
                }
            }
            observer.addOnWindowFocusChangeListener(listener)
            onDispose {
                basicVisit.retire()
                motion.end()
                trackpadOpen = false
                keyReview = null
                scroll.clear()
                if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener)
            }
        }
        if (scroll.hasTarget) LaunchedEffect(scroll,horizontal,vertical) {
            snapshotFlow { horizontal.value to vertical.value }.collect { (x,y) -> scroll.originChanged(x,y) }
        }
    }
    val reviewKeys = keyReview
    if (reviewKeys != null) {
        val paste = reviewKeys.paste
        fun dispatch(action: () -> Unit) {
            if (keyReview !== reviewKeys) return
            keyReview = null // Consume before dispatch; never queue a second tap.
            if (keysAllowed()) action()
        }
        ViewerKeys(account,run.port,window.isWindowFocused && !run.inputBusy,
            send = { dispatch { run.switchWindows(frame) } },
            cancel = { if (keyReview === reviewKeys) keyReview = null },
            sendTerminal = { dispatch { run.sendTerminalShortcut(frame) } },
            sendPaste = if (clip != null && paste != null && clip.canPaste(paste)) ({
                dispatch { run.pasteRemoteClipboard(frame,clip,paste) }
            }) else null)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        val mode = s(if (run.interactive) R.string.vnc_control else R.string.vnc_view_only)
        Text(s(R.string.vnc_resolution,mode,frame.width,frame.height),
            Modifier.weight(1f),style = Small,color = if (run.interactive) Orange else Green)
        if (review != null) TextButton({ if (!trackpadOpen) review() },enabled = !trackpadOpen && !transferring) {
            Text(s(R.string.png_review))
        }
        TextButton({
            if (!trackpadOpen) { scroll.clear(); zoom = if (zoom == 4) 1 else zoom * 2 }
        },enabled = !trackpadOpen) {
            Text(if (zoom == 4) s(R.string.vnc_fit) else s(R.string.vnc_zoom,zoom * 2))
        }
        if (expand != null) TextButton({
            if (!trackpadOpen && activeCanvas() && !run.inputBusy && !typing && !transferring &&
                clip?.showing != true && images?.reviewing != true && images?.bitmap == null &&
                keyReview == null && view.isAttachedToWindow && view.hasWindowFocus() &&
                window.isWindowFocused && lifecycle.currentState == Lifecycle.State.RESUMED && run.owns(frame)) {
                admittedVisit.retire()
                scroll.clear()
                expand()
            }
        },enabled = !trackpadOpen && !run.inputBusy && window.isWindowFocused && !transferring) {
            Text(s(R.string.viewer_expand_display))
        }
    }
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().background(Color.Black)) {
        val scale = minOf(constraints.maxWidth.toDouble() / frame.width,
            constraints.maxHeight.toDouble() / frame.height) * zoom
        val w = (frame.width * scale).roundToInt().coerceAtLeast(1)
        val h = (frame.height * scale).roundToInt().coerceAtLeast(1)
        key(zoom) {
            Box(Modifier.fillMaxSize().horizontalScroll(horizontal).verticalScroll(vertical),
                contentAlignment = Alignment.Center) {
                val choosing = scroll.choosing
                val pointer = if (!run.interactive || !window.isWindowFocused || trackpadOpen) Modifier else Modifier
                    .onGloballyPositioned { scroll.layout(it.size,it.positionInWindow()) }
                    .pointerInput(run,frame,scroll,choosing,admittedVisit) {
                        fun at(point: Offset, button: UByte) {
                            if (!basicInputAllowed()) return
                            val x = viewerAxis(point.x,size.width,frame.width) ?: return
                            val y = viewerAxis(point.y,size.height,frame.height) ?: return
                            // A gesture admitted for targeting cannot become a click
                            // if its mode was invalidated between down and up.
                            if (choosing || scroll.choosing) {
                                if (choosing && button.toInt() == 1 && wheelAllowed())
                                    scroll.place(x,y,size,horizontal.value,vertical.value)
                            } else if (run.click(x,y,button)) motion.aim(ViewerPointerPoint(x,y))
                        }
                        detectTapGestures(onTap = { at(it,1u) },onLongPress = { at(it,3u) })
                    }
                ViewerFramebuffer(frame,label,Modifier.size(with(density) { w.toDp() },with(density) { h.toDp() }),
                    pointer,requestedPoint.takeIf { trackpadOpen })
            }
        }
        if (scroll.choosing) Text(s(R.string.viewer_scroll_hint),Modifier.align(Alignment.TopCenter)
            .padding(6.dp).background(Background).padding(6.dp),style = Small,color = Ink)
    }
    if (run.interactive && trackpadOpen) {
        TextButton({
            if (admittedVisit.admits { trackpadOpen }) {
                retireBasicVisit()
                trackpadOpen = false
            }
        }) { Text(s(R.string.viewer_trackpad_close)) }
        ViewerTrackpad(motion,admittedVisit,::padAllowed,{ point ->
            padAllowed() && run.movePointer(frame,point)
        }) { point -> if (padAllowed()) requestedPoint = point }
        return
    }
    if (run.interactive) {
        val notice = images?.message?.takeIf { it != 0 } ?: clip?.message ?: 0
        if (images?.busy == true && images.message != 0) ViewerImageReceiving(images)
        else Row(verticalAlignment = Alignment.CenterVertically) {
            Text(s(if (notice == 0) R.string.vnc_input_hint else notice),Modifier.weight(1f),style = Body,
                color = if (notice == 0) Muted else Ink)
            TextButton({
                if (foregroundControl() && !trackpadOpen && !run.inputBusy &&
                    clip?.busy != true && images?.busy != true) {
                    retireBasicVisit()
                    scroll.clear()
                    trackpadOpen = true
                }
            },enabled = window.isWindowFocused && !transferring && !run.inputBusy) {
                Text(s(R.string.viewer_trackpad))
            }
            TextButton({
                if (keyReview == null && keysAllowed()) {
                    retireBasicVisit()
                    scroll.clear()
                    keyReview = ViewerKeyReview(clip?.pasteReceipt)
                }
            },
                enabled = window.isWindowFocused && !transferring && !run.inputBusy) {
                Text(s(R.string.viewer_keys))
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            if (clip != null) TextButton({
                if (!trackpadOpen) { images?.discard(); clip.open() }
            },enabled = !run.inputBusy && !transferring) {
                Text(s(R.string.clip_button))
            }
            if (images != null) TextButton({
                if (!trackpadOpen) { clip?.discard(); images.openReview() }
            },enabled = !run.inputBusy && !transferring) {
                Text(s(R.string.rdp_image_button))
            }
            if (run.typingAvailable) TextButton({ if (!trackpadOpen && activeCanvas()) typing = true },enabled = !run.inputBusy && !transferring) {
                Text(s(R.string.viewer_type))
            }
            for ((label,key) in keys) TextButton({ if (basicInputAllowed()) run.key(key) },
                enabled = window.isWindowFocused && !run.inputBusy) { Text(label) }
            val eligible = window.isWindowFocused && !transferring && !run.inputBusy
            TextButton({ if (wheelAllowed()) scroll.choose() },enabled = eligible) {
                Text(s(if (scroll.choosing) R.string.viewer_scroll_cancel else R.string.viewer_scroll_target))
            }
            val aimed = eligible && scroll.hasTarget && scroll.ready(horizontal.value,vertical.value)
            TextButton({ if (wheelAllowed()) scroll.send(run,horizontal.value,vertical.value,true) },enabled = aimed) {
                Text(s(R.string.viewer_scroll_up))
            }
            TextButton({ if (wheelAllowed()) scroll.send(run,horizontal.value,vertical.value,false) },enabled = aimed) {
                Text(s(R.string.viewer_scroll_down))
            }
        }
    } else Text(s(R.string.vnc_readonly_hint),Modifier.padding(vertical = 8.dp),style = Body,color = Muted)
}

/** This is the already-open remote frame, not a new connection or an Android full-screen request. */
@Composable
internal fun ColumnScope.ExpandedViewerDisplay(frame: ViewerFrame, label: String) {
    val description = s(R.string.viewer_expanded_display_label,label)
    val density = LocalDensity.current
    BoxWithConstraints(
        Modifier.weight(1f).fillMaxWidth().background(Color.Black),contentAlignment = Alignment.Center,
    ) {
        val fit = fitViewerFrame(constraints.maxWidth,constraints.maxHeight,frame.width,frame.height)
        if (fit != null) ViewerFramebuffer(frame,description,Modifier.size(
            with(density) { fit.width.toDp() },with(density) { fit.height.toDp() },
        ))
    }
}

@Composable
private fun ViewerFramebuffer(
    frame: ViewerFrame, label: String, bounds: Modifier, pointer: Modifier = Modifier, requested: ViewerPointerPoint? = null,
) {
    Canvas(bounds.semantics { contentDescription = label }.then(pointer)) {
        if (frame.revision != 0) {
            drawImage(frame.image,dstSize = IntSize(size.width.roundToInt(),size.height.roundToInt()))
            // A local guide to the last requested position, not a server cursor acknowledgement.
            if (requested != null) clipRect {
                val point = Offset((requested.x.toFloat() + 0.5f) * size.width / frame.width,
                    (requested.y.toFloat() + 0.5f) * size.height / frame.height)
                drawCircle(Color.Black,5.dp.toPx(),point)
                drawCircle(Color.White,3.dp.toPx(),point)
            }
        }
    }
}
