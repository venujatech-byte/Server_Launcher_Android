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
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import java.util.concurrent.atomic.AtomicReference
import uniffi.server_launcher_core.ReviewedSystemService
import uniffi.server_launcher_core.SystemServiceResult
import uniffi.server_launcher_core.SystemUnitOutcome
import uniffi.server_launcher_core.UnitAction

private fun SystemServiceResult.result(approval: SystemServiceApproval? = null): ExecutionOutput {
    val exit = when (outcome) {
        SystemUnitOutcome.LEGACY, SystemUnitOutcome.REFUSED_BEFORE_QUEUE -> output.exitCode.toLong()
        SystemUnitOutcome.QUEUED, SystemUnitOutcome.UNCONFIRMED -> null
    }
    return ExecutionOutput(output.stdout, output.stderr, exit, output.truncated,
        systemServiceApproval = approval, systemServiceQueued = outcome == SystemUnitOutcome.QUEUED)
}

internal fun systemServiceRequest(a: Actions, unit: String, action: UnitAction, notice: Int): WorkRequest? {
    val owner = a.verifiedSession ?: return null
    val workspace = a.workspace
    val ticket = VaultLease.owners.state.value.id
    return WorkRequest(workspace, ActivityKind.Service, notice, {
        !it.preview && !it.covered && !it.deviceWorkspace && it.workspace == workspace &&
            it.verifiedSession === owner && VaultLease.current(ticket)
    }) {
        val task = owner.prepareSystemService(unit, action) ?: return@WorkRequest null
        try {
            PreparedWork(task.preview(), task::close) {
                val wire = task.run()
                wire.result(wire.sudo?.let { SystemServiceApproval(owner, workspace, ticket, unit, it) })
            }
        } catch (failure: Exception) {
            task.close()
            throw failure
        }
    }
}

private fun SystemServiceApproval.matches(a: Actions, unit: String) = this.unit == unit &&
    !a.preview && !a.covered && !a.deviceWorkspace && a.workspace == workspace &&
    a.verifiedSession === owner && VaultLease.current(ticket)

internal class SystemdServiceSudoHandoff(task: ReviewedSystemService, approval: SystemServiceApproval) {
    private val pending = AtomicReference<ReviewedSystemService?>(task)
    val request = WorkRequest(approval.workspace, ActivityKind.Service, R.string.service_unit_sudo_notice, {
        approval.matches(it, approval.unit)
    }) {
        val staged = pending.getAndSet(null) ?: return@WorkRequest null
        try {
            PreparedWork(staged.preview(), staged::close) { staged.run().result() }
        } catch (failure: Exception) {
            staged.close()
            throw failure
        }
    }
    fun discardUnused() { pending.getAndSet(null)?.close() }
}

@Composable
internal fun SystemdServiceDenied(
    a: Actions, title: String, unit: String, result: ExecutionOutput, approval: SystemServiceApproval,
    back: () -> Unit, review: (SystemdServiceSudoHandoff) -> Unit,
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
    val focused = reviewWindowFocus(approval, ::retire)
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { retire() }
    DisposableEffect(approval) {
        onDispose {
            retire()
            approval.receipt.close()
        }
    }
    val same = approval.matches(a, unit)
    LaunchedEffect(same) { if (!same) retire() }
    ExecutionResultWithActions(title, result, back) {
        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(s(if (retired) R.string.service_unit_sudo_expired else R.string.service_unit_sudo_denied),
                style = Body, color = Muted)
            TextButton(enabled = same && !retired, onClick = {
                if (!retired && focused() && lifecycle.currentState == Lifecycle.State.RESUMED &&
                    approval.matches(latest, unit)) {
                    val task = try { approval.receipt.prepare() } catch (_: Exception) { null }
                    retire()
                    if (task != null) review(SystemdServiceSudoHandoff(task, approval))
                }
            }) { Text(s(R.string.service_reload_sudo_review_action)) }
        }
    }
}
