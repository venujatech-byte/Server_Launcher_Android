package dev.serverlauncher.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.ReviewedTask
import uniffi.server_launcher_core.powerCommand

private fun safePowerLabel(value: String) = readableOutput(value.take(253))
    .replace("\n", " ").replace("\t", " ")

private fun powerRoute(a: Actions, host: Host, info: Remote, restart: Boolean): PowerRoute? {
    val config = a.connection?.host?.config ?: return null
    if (a.preview || host.id != a.workspace || config.id != a.workspace ||
        config.address != info.address || config.user != info.user || config.port.toInt() != info.port ||
        !hasVerifiedRoute(config.strict, config.address, info.fingerprint)) return null
    return PowerRoute(a.workspace, config.user, config.address, info.port, info.fingerprint, restart)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Power(a: Actions, host: Host, info: Remote, samples: Samples?) {
    val name = safePowerLabel(host.name)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var restart by remember(a.workspace) { mutableStateOf(true) }
    var busy by remember(a.workspace) { mutableStateOf(false) }
    var message by remember(a.workspace) { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<PowerReview<ReviewedTask>?>(null) }
    val session = a.connection?.session
    val route = powerRoute(a, host, info, restart)
    val running = runningPorts(a)

    fun foreground() = lifecycle.currentState == Lifecycle.State.RESUMED && !a.covered && !a.preview
    fun cancel() {
        pending?.retire()
        pending = null
    }
    // No auth callback queues a power operation. Login is always a separate
    // action on Overview; pause, cancelled auth and navigation retain no ticket.
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) cancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); cancel() }
    }
    LaunchedEffect(pending, route, session, a.covered) {
        val review = pending ?: return@LaunchedEffect
        if (foreground() && review.valid(route, session)) delay(ReviewGate.WINDOW)
        if (pending === review) {
            cancel()
            message = R.string.execution_expired
        }
    }

    fun prepare() {
        if (busy || pending != null) return
        message = R.string.connect_first
        if (!foreground() || route == null || session == null || a.connection?.session !== session) return
        val command = powerCommand(restart)
        var task: ReviewedTask? = null
        try {
            val opened = SystemClock.elapsedRealtime()
            val work = session.preparePower(restart) ?: return
            task = work
            val preview = work.preview()
            if (!route.matches(preview, command)) return
            pending = PowerReview(route, session, preview, opened, work)
            task = null
            message = 0
        } catch (_: Exception) {
            message = R.string.execution_unavailable
        } finally { task?.close() }
    }

    fun confirm(review: PowerReview<ReviewedTask>) {
        if (busy || pending !== review) return
        val task = review.admit(SystemClock.elapsedRealtime(), powerRoute(a, host, info, restart),
            a.connection?.session, foreground())
        pending = null
        if (task == null) {
            message = R.string.execution_expired
            return
        }
        busy = true
        message = R.string.execution_waiting
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var outcome = ActivityResultCode.Warning
            try {
                ActivityLog.record(review.route.workspace, ActivityKind.Host, ActivityResultCode.Started)
                val result = task.run()
                when {
                    result.exitCode != 0u -> {
                        message = R.string.power_rejected
                        outcome = ActivityResultCode.Failed
                    }
                    result.truncated -> message = R.string.power_unknown
                    else -> {
                        message = R.string.power_sent
                        outcome = ActivityResultCode.Success
                        if (a.connection?.session === review.owner) a.connection.close()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The network can drop before the host returns an exit status.
                // Never interpret a disconnect as a successful reboot or retry.
                message = R.string.power_unknown
            } finally {
                task.close()
                busy = false
                ActivityLog.record(review.route.workspace, ActivityKind.Host, outcome)
            }
        }
    }

    ScreenScaffold(s(R.string.power), s(R.string.workspace_ssh, name), a.back,
        actions = { BottomActions(s(if (restart) R.string.review_restart else R.string.review_shutdown),
            ::prepare, s(R.string.cancel_run), a.back, true,
            if (restart) R.drawable.ic_refresh_cw else R.drawable.ic_power, enabled = !busy && !a.preview) }) {
        if (message != 0) Text(s(message), color = when {
            busy -> Blue
            message == R.string.power_sent -> Green
            else -> Red
        }, style = Body)
        Card {
            ListRow(R.drawable.ic_server, name, s(R.string.up_detail, safePowerLabel(host.os), info.uptime),
                Tone.Good, large = true) { HostStatus(host) }
        }
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.choose_action))
        Rows {
            for (reboot in listOf(true, false)) {
                ListRow(if (reboot) R.drawable.ic_refresh_cw else R.drawable.ic_power,
                    s(if (reboot) R.string.restart else R.string.shutdown),
                    s(if (reboot) R.string.reboot_remote else R.string.turn_off),
                    if (reboot) Tone.Info else Tone.Danger, {
                        if (!busy && pending == null) restart = reboot
                    }) {
                    if (restart == reboot) Glyph(R.drawable.ic_check, Blue)
                    else androidx.compose.material3.RadioButton(false, null)
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        val jobs = samples?.jobs
        KeyValueCard(s(R.string.sessions) to (samples?.sessions?.toString()
            ?: a.connection?.stats?.sessions?.toString() ?: "–"),
            s(R.string.running_servers) to (samples?.servers?.count { it.running }?.toString()
                ?: running?.let { ports -> a.servers.count { it.port.toInt() in ports }.toString() } ?: "–"),
            s(R.string.jobs) to when {
                jobs == null -> s(R.string.not_checked)
                jobs > 0 -> s(R.string.in_progress, jobs)
                else -> s(R.string.none)
            }, highlight = Tone.Warn)
        Spacer(Modifier.height(18.dp))
        InfoBanner(Tone.Warn, s(R.string.disconnect_sessions), s(R.string.affects, name), R.drawable.ic_triangle_alert)
    }
    val review = pending
    if (review != null && review.valid(route, session) && !a.covered) {
        ModalBottomSheet(onDismissRequest = ::cancel, containerColor = SurfaceColor) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(18.dp)) {
                Text(name, style = Label, color = Ink)
                Text(review.preview, style = Mono, color = Ink)
                Text(s(R.string.affects, name), style = Body, color = Orange)
                BottomActions(s(if (review.route.restart) R.string.restart else R.string.shutdown),
                    { confirm(review) }, s(R.string.cancel_run), ::cancel, true)
            }
        }
    }
}
