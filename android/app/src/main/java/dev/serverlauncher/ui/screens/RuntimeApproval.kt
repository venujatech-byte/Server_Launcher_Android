package dev.serverlauncher.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.ReviewGate
import dev.serverlauncher.data.outputChunks
import dev.serverlauncher.ui.theme.SurfaceColor
import kotlinx.coroutines.delay

/** A queued tap cannot confirm a replaced, hidden, dismissed or already submitted review. */
@Composable
internal fun reviewActions(subject: Any?, enabled: Boolean, close: () -> Unit, confirm: () -> Unit):
    Pair<() -> Unit, () -> Unit> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val current by rememberUpdatedState(enabled)
    val gate = remember(subject, lifecycle) { ReviewGate(SystemClock.elapsedRealtime()) }
    val dismiss: () -> Unit = { if (gate.finish()) close() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { dismiss() }
    DisposableEffect(gate) { onDispose { gate.finish() } }
    LaunchedEffect(gate, enabled) {
        if (enabled) delay(ReviewGate.WINDOW)
        dismiss()
    }
    val approve: () -> Unit = {
        val active = current && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        if (gate.admit(SystemClock.elapsedRealtime(), active) && gate.finish()) confirm()
        else dismiss()
    }
    return approve to dismiss
}

@Composable
internal fun ReviewText(text: String) {
    // A 64 KiB newline-heavy payload must not be measured as one enormous Text node.
    val chunks = remember(text) { outputChunks(text) }
    val scroll = remember(text) { LazyListState() }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp), state = scroll) { outputBlocks(chunks) }
}

@Composable
internal fun ConfirmOnce(title: String, text: String, action: String, close: () -> Unit,
                         enabled: Boolean = true, confirm: () -> Unit) = key(title, text, action) {
    // A persistent Compose clickable reuses its latest callback even for a queued old gesture.
    // Replacing the review must also replace the underlying button nodes.
    val (approve, dismiss) = reviewActions(Unit, enabled, close, confirm)
    AlertDialog(onDismissRequest = dismiss, containerColor = SurfaceColor,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(title) },
        text = { ReviewText(text) },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.cancel_run)) } },
        confirmButton = { TextButton(approve, enabled = enabled) { Text(action) } })
}
