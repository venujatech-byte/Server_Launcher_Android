package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.VaultOwners
import dev.serverlauncher.ui.kit.KeyValueCard
import dev.serverlauncher.ui.kit.ScreenScaffold
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.Body
import dev.serverlauncher.ui.theme.Muted
import dev.serverlauncher.ui.theme.Red
import kotlinx.coroutines.*
import uniffi.server_launcher_core.LogicalCpuExecution

/** One manual sample; neither CPU clock readings nor monitor Follow use this query. */
@Composable
internal fun LogicalCpuUsage(a: Actions, target: String, back: () -> Unit) {
    val vault by VaultLease.owners.state.collectAsState()
    val workspace = a.workspace
    val connection = a.connection ?: return
    if (a.preview || a.covered || vault.phase != VaultOwners.Phase.Open) return
    val session = a.verifiedSession ?: return
    val ticket = vault.id
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = LocalView.current
    key(workspace, connection, session, ticket, lifecycle, view) {
        val current by rememberUpdatedState(a)
        val scope = rememberCoroutineScope()
        var focused by remember { mutableStateOf(view.hasWindowFocus()) }
        var job by remember { mutableStateOf<Job?>(null) }
        var result by remember { mutableStateOf<List<LogicalCpuExecution>?>(null) }
        var failed by remember { mutableStateOf(false) }
        fun owns() = !current.preview && !current.covered && current.workspace == workspace &&
            current.connection === connection && VaultLease.current(ticket) &&
            view.isAttachedToWindow && view.hasWindowFocus() &&
            lifecycle.currentState == Lifecycle.State.RESUMED && current.verifiedSession === session
        fun clear() {
            val pending = job
            job = null
            result = null
            failed = false
            pending?.cancel()
        }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { clear() }
        DisposableEffect(view) {
            val tree = view.viewTreeObserver
            val listener = ViewTreeObserver.OnWindowFocusChangeListener {
                focused = it
                if (!it) clear()
            }
            tree.addOnWindowFocusChangeListener(listener)
            focused = view.hasWindowFocus()
            onDispose {
                if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener)
                clear()
            }
        }
        fun sample() {
            if (job != null || !owns()) return
            result = null
            failed = false
            val pending = scope.launch(start = CoroutineStart.LAZY) {
                val request = coroutineContext[Job]
                try {
                    if (job !== request || !isActive || !owns()) return@launch
                    val reading = try {
                        session.logicalCpuExecution().takeIf(::validExecution)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (job === request && isActive && owns()) {
                        result = reading
                        failed = reading == null
                    }
                } finally {
                    if (job === request) job = null
                }
            }
            job = pending
            if (!pending.start()) job = null
        }
        fun close() { clear(); back() }
        BackHandler(onBack = ::close)
        ScreenScaffold(s(R.string.logical_cpu_title), target, ::close, scroll = false) {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    Text(s(R.string.logical_cpu_hint), style = Body, color = Muted)
                    TextButton(onClick = ::sample, enabled = focused && job == null) {
                        Text(s(R.string.logical_cpu_sample))
                    }
                    if (job != null) Text(s(R.string.monitor_sampling), style = Body, color = Muted)
                    if (failed) Text(s(R.string.logical_cpu_failed), style = Body, color = Red)
                }
                items(result.orEmpty(), key = { it.cpu.toInt() }) { row ->
                    val percent = row.executionPercent
                    val value = when {
                        percent == null -> s(R.string.logical_cpu_unavailable)
                        percent > 0.0 && percent < 0.1 -> s(R.string.logical_cpu_small)
                        else -> s(R.string.logical_cpu_percent, percent)
                    }
                    KeyValueCard(s(R.string.logical_cpu_row, row.cpu.toInt()) to value)
                }
            }
        }
    }
}

// Validate the small result before the lazy list uses CPU IDs as stable keys.
private fun validExecution(result: List<LogicalCpuExecution>): Boolean =
    result.size in 1..256 && result.any { it.executionPercent != null } &&
        result.indices.all { index ->
            val row = result[index]
            (index == 0 || result[index - 1].cpu < row.cpu) &&
                (row.executionPercent?.let { it.isFinite() && it in 0.0..100.0 } ?: true)
        }
