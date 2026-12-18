package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.Body
import dev.serverlauncher.ui.theme.Ink
import dev.serverlauncher.ui.theme.Muted
import dev.serverlauncher.ui.theme.Red
import kotlinx.coroutines.*
import uniffi.server_launcher_core.ProcessIoReview
import uniffi.server_launcher_core.ProcessIoSample

/** Review the current process, not the potentially stale occupant in the list. */
@Composable
internal fun ProcessIoRate(a: Actions, selectedPid: String, ownsPane: () -> Boolean = { true }) {
    val session = a.verifiedSession ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = LocalView.current
    key(a.workspace, session, selectedPid, lifecycle, view) {
        val current by rememberUpdatedState(a)
        val paneCurrent by rememberUpdatedState(ownsPane)
        val scope = rememberCoroutineScope()
        var prepared by remember { mutableStateOf<ProcessIoReview?>(null) }
        var job by remember { mutableStateOf<Job?>(null) }
        var result by remember { mutableStateOf<ProcessIoSample?>(null) }
        var failed by remember { mutableStateOf(false) }
        fun owns() = paneCurrent() && !current.preview && !current.covered && current.verifiedSession === session &&
            view.hasWindowFocus() && lifecycle.currentState == Lifecycle.State.RESUMED
        fun clear() {
            job?.cancel()
            job = null
            prepared?.close()
            prepared = null
            result = null
            failed = false
        }
        fun run(used: ProcessIoReview? = null, work: suspend () -> Unit) {
            val next = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    if (owns()) work()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (isActive && owns()) failed = true
                } finally {
                    if (job === coroutineContext[Job]) job = null
                }
            }
            if (used != null) next.invokeOnCompletion { used.close() }
            job = next
            if (!next.start()) job = null
        }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { clear() }
        DisposableEffect(view) {
            val tree = view.viewTreeObserver
            val listener = ViewTreeObserver.OnWindowFocusChangeListener { if (!it) clear() }
            tree.addOnWindowFocusChangeListener(listener)
            onDispose {
                if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener)
                clear()
            }
        }
        Column {
            val plan = prepared
            if (plan == null) {
                TextButton(enabled = job == null, onClick = {
                    if (job == null && prepared == null && owns()) {
                        result = null
                        failed = false
                        run {
                            val ready = session.prepareProcessIoRate(selectedPid)
                            if (owns() && currentCoroutineContext().isActive) prepared = ready else ready.close()
                        }
                    }
                }) { Text(s(R.string.monitor_io_rate_review)) }
            } else key(plan) {
                val preview = remember(plan) { plan.identity() }
                val (measure, dismiss) = reviewActions(plan, job == null, {
                    if (prepared === plan) {
                        prepared = null
                        plan.close()
                    }
                }) {
                    if (prepared === plan) {
                        prepared = null
                        if (job == null && owns()) run(plan) {
                            val reading = plan.measure()
                            if (owns() && currentCoroutineContext().isActive) result = reading
                        } else plan.close()
                    }
                }
                Text(s(R.string.monitor_io_rate_identity), style = Body, color = Muted)
                Text(preview, style = Body, color = Ink)
                Row {
                    TextButton(measure) { Text(s(R.string.monitor_io_rate_measure)) }
                    TextButton(dismiss) { Text(s(R.string.cancel_run)) }
                }
            }
            if (job != null) Text(s(R.string.monitor_io_rate_loading), style = Body, color = Muted)
            if (failed) Text(s(R.string.monitor_io_rate_unavailable), style = Body, color = Red)
            result?.let {
                Text(s(R.string.monitor_io_rate_values, it.readRate, it.writeRate, it.elapsedMs.toInt()), style = Body, color = Ink)
            }
        }
    }
}
