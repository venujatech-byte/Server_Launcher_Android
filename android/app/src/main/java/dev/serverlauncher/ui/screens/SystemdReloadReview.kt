package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.data.SystemReloadApproval
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import java.util.concurrent.atomic.AtomicReference
import uniffi.server_launcher_core.ReviewedTask
import uniffi.server_launcher_core.TaskResult

private fun TaskResult.reloadOutput(approval: SystemReloadApproval? = null) =
    ExecutionOutput(stdout,stderr,exitCode.toLong(),truncated,systemReloadApproval = approval)

internal fun systemManagerReloadRequest(a: Actions, notice: Int): WorkRequest? {
    val owner = a.verifiedSession ?: return null
    val ticket = VaultLease.owners.state.value.id
    return WorkRequest(a.workspace,ActivityKind.Service,notice,{
        it.workspace == a.workspace && it.verifiedSession === owner && VaultLease.current(ticket)
    }) {
        val task = owner.prepareSystemManagerReload() ?: return@WorkRequest null
        try {
            PreparedWork(task.preview(),task::close) {
                val result = task.run()
                result.output.reloadOutput(result.sudo?.let { SystemReloadApproval(owner,a.workspace,ticket,it) })
            }
        } catch (failure: Exception) {
            task.close()
            throw failure
        }
    }
}

private fun SystemReloadApproval.matches(a: Actions) = !a.preview && !a.covered && !a.deviceWorkspace &&
    a.workspace == workspace && a.verifiedSession === owner && VaultLease.current(ticket)

internal class SystemdSudoHandoff(task: ReviewedTask, private val approval: SystemReloadApproval) {
    private val pending = AtomicReference<ReviewedTask?>(task)
    val request = WorkRequest(approval.workspace,ActivityKind.Service,
        R.string.service_reload_sudo_notice,approval::matches) {
        val taken = pending.getAndSet(null) ?: return@WorkRequest null
        try {
            PreparedWork(taken.preview(),taken::close) { taken.run().reloadOutput() }
        } catch (failure: Exception) {
            taken.close()
            throw failure
        }
    }
    fun discardUnused() { pending.getAndSet(null)?.close() }
}

/** A separate approval after the native route proved a pre-reload D-Bus denial. */
@Composable
internal fun SystemdReloadOutput(
    a: Actions, title: String, result: ExecutionOutput, approval: SystemReloadApproval,
    back: () -> Unit, review: (SystemdSudoHandoff) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latest by rememberUpdatedState(a)
    var retired by remember(approval) { mutableStateOf(false) }
    fun retire() {
        if (!retired) {
            retired = true
            approval.receipt.retire()
        }
    }
    val focused = reviewWindowFocus(approval,::retire)
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { retire() }
    DisposableEffect(approval) {
        onDispose {
            retire()
            approval.receipt.close()
        }
    }
    val sameRoute = approval.matches(a)
    LaunchedEffect(sameRoute) { if (!sameRoute) retire() }
    ExecutionResultWithActions(title,result,back) {
        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(s(if (retired) R.string.service_reload_sudo_expired else R.string.service_reload_sudo_denied),
                style = Body,color = Muted)
            TextButton(enabled = sameRoute && !retired,onClick = {
                if (!retired && focused() && lifecycle.currentState == Lifecycle.State.RESUMED && approval.matches(latest)) {
                    val task = try { approval.receipt.prepare() } catch (_: Exception) { null }
                    retire()
                    if (task != null) review(SystemdSudoHandoff(task,approval))
                }
            }) { Text(s(R.string.service_reload_sudo_review_action)) }
        }
    }
}
