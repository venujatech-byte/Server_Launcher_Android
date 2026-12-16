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
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityResultCode
import dev.serverlauncher.ui.kit.SecureWindow
import dev.serverlauncher.ui.theme.*

@Composable
internal fun ViewerPanel(
    run: ViewerRun, title: String, label: String, account: String,
    record: (ActivityResultCode) -> Unit, dismiss: () -> Unit, approval: @Composable () -> Unit,
) {
    SecureWindow()
    val close = { run.close(); dismiss() }
    DisposableEffect(run) { onDispose { run.close() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { close() }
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
        // A sharing session must not outlive its foreground window, including multi-window changes.
        if (run.clipboardApproved) {
            val view = LocalView.current
            DisposableEffect(run,view) {
                val observer = view.viewTreeObserver
                val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused -> if (!focused) close() }
                observer.addOnWindowFocusChangeListener(listener)
                onDispose { if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener) }
            }
        }
        Column(Modifier.fillMaxSize().background(Background).safeDrawingPadding().imePadding()
            .padding(horizontal = 12.dp,vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title,Modifier.weight(1f),style = Section,color = Ink,
                    maxLines = 1,overflow = TextOverflow.Ellipsis)
                val running = run.started && run.failure == 0
                TextButton(close) {
                    Text(s(if (running) R.string.vnc_disconnect else R.string.back),color = if (running) Red else Blue)
                }
            }
            when {
                run.failure != 0 -> Text(s(run.failure),style = Body,color = Red)
                frame != null && visible -> key(run) { ViewerContent(run,frame,label,account) }
                run.started -> Text(s(R.string.connecting),style = Body,color = Muted)
                else -> key(run) { approval() }
            }
        }
    }
}
