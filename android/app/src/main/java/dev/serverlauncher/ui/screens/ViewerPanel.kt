package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityResultCode
import dev.serverlauncher.data.AndroidRdpAudio
import dev.serverlauncher.data.RdpAudioStop
import dev.serverlauncher.ui.kit.SecureWindow
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.delay

@Composable
internal fun ViewerPanel(
    run: ViewerRun, title: String, label: String, account: String,
    record: (ActivityResultCode) -> Unit, dismiss: () -> Unit, sshPin: String = "", approval: @Composable () -> Unit,
) {
    SecureWindow()
    val close = { run.close(); dismiss() }
    DisposableEffect(run) { onDispose { run.close() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { close() }
    LaunchedEffect(run) {
        val remaining = run.imageRemaining() ?: return@LaunchedEffect
        delay(remaining)
        if (!run.started) close() else run.expireOffer()
    }
    val frame = run.frame
    // A transport can open before it draws anything. Do not count a blank bitmap as a session.
    val visible by remember(frame) { derivedStateOf { frame != null && frame.revision != 0 } }
    LaunchedEffect(run,run.failure,visible) {
        if (run.failure != 0) record(ActivityResultCode.Failed)
        else if (visible) record(ActivityResultCode.Success)
    }
    Dialog(onDismissRequest = close,properties = DialogProperties(
        dismissOnClickOutside = false,usePlatformDefaultWidth = false,securePolicy = SecureFlagPolicy.SecureOn,
    )) {
        val sound = run.sound
        val playing = sound?.takeIf { it.ended == null }
        // Register before a tap can dispatch credentials. Rebinding after start would miss early loss.
        val view = LocalView.current
        DisposableEffect(run,view) {
            val observer = view.viewTreeObserver
            val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
                if (!focused) {
                    run.sound?.stop(RdpAudioStop.Inactive)
                    val opening = (run.frame?.revision ?: 0) == 0
                    if (opening || run.clipboardApproved || run.imagePreviewApproved || run.document != null || run.hasImageOffer) close()
                }
            }
            observer.addOnWindowFocusChangeListener(listener)
            onDispose { if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener) }
        }
        if (playing != null && visible && frame != null) {
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            DisposableEffect(playing,view,lifecycle,frame) {
                playing.play(AndroidRdpAudio(view.context,lifecycle)) {
                    lifecycle.currentState == Lifecycle.State.RESUMED && view.hasWindowFocus() && run.owns(frame)
                }
                onDispose { playing.stop(RdpAudioStop.Inactive) }
            }
        }
        Column(Modifier.fillMaxSize().background(Background).safeDrawingPadding().imePadding()
            .padding(horizontal = 12.dp,vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title,Modifier.weight(1f),style = Section,color = Ink,
                    maxLines = 1,overflow = TextOverflow.Ellipsis)
                val running = run.started && run.failure == 0
                if (playing != null) TextButton({ playing.stop() }) { Text(s(R.string.rdp_mute)) }
                TextButton(close) {
                    Text(s(if (running) R.string.vnc_disconnect else R.string.back),color = if (running) Red else Blue)
                }
            }
            sound?.ended?.let { reason ->
                val notice = when (reason) {
                    RdpAudioStop.Muted -> R.string.viewer_audio_off
                    RdpAudioStop.Unavailable, RdpAudioStop.Format -> R.string.rdp_audio_unavailable
                    else -> R.string.rdp_audio_stopped
                }
                Text(s(notice),style = Small,color = Muted)
            }
            if (run.document != null && visible && run.failure == 0) {
                Text(s(R.string.rdp_file_offered),style = Small,color = Muted)
            }
            when {
                run.failure != 0 -> Text(s(run.failure),style = Body,color = Red)
                frame != null && visible -> key(run) { ViewerContent(run,frame,label,account,sshPin) }
                run.started -> Text(s(R.string.connecting),style = Body,color = Muted)
                else -> key(run) { approval() }
            }
        }
    }
}
