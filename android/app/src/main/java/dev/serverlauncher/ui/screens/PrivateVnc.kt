package dev.serverlauncher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*

@Composable
internal fun PrivateVnc(a: Actions, address: String, service: String) {
    if (a.preview || a.deviceWorkspace) return
    val host = a.connection?.host ?: return
    val config = host.config ?: return
    if (host.id != a.workspace) return
    val session = a.verifiedSession
    val port = vncPort(config.address,address,service)
    var open by remember(session,port,address,a.covered) { mutableStateOf(false) }
    SectionHeader(s(R.string.vnc_private))
    when {
        port == null -> Text(s(R.string.vnc_scope),style = Body,color = Muted)
        session == null -> TextButton({ a.go(Page.Overview) }) { Text(s(R.string.vnc_need_ssh)) }
        else -> {
            val account = accountEndpoint(config.address,config.port.toInt(),config.user)
            Text(s(R.string.vnc_path,account,port.toInt()),style = Mono,color = Ink)
            TextButton({ if (!a.covered && a.verifiedSession === session) open = true }) { Text(s(R.string.vnc_review)) }
            if (open) {
                val owner = rememberCoroutineScope()
                val latest by rememberUpdatedState(a)
                val run = remember(session,port) {
                    VncRun(owner,session,port) { !latest.covered && latest.verifiedSession === session }
                }
                VncPanel(run,account,host.info?.fingerprint.orEmpty(),port,
                    { ActivityLog.record(a.workspace,ActivityKind.Desktop,it) }) { open = false }
            }
        }
    }
    SectionHeader(s(R.string.vnc_external))
}

@Composable
internal fun VncPanel(
    run: VncRun, account: String, pin: String, port: UShort,
    record: (ActivityResultCode) -> Unit, dismiss: () -> Unit,
) {
    SecureWindow()
    val close = { run.close(); dismiss() }
    DisposableEffect(run) { onDispose { run.close() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { close() }
    val frame = run.frame
    LaunchedEffect(run.failure,frame) {
        if (run.failure != 0) record(ActivityResultCode.Failed)
        else if (frame != null) record(ActivityResultCode.Success)
    }
    Dialog(onDismissRequest = close,properties = DialogProperties(
        dismissOnClickOutside = false,usePlatformDefaultWidth = false,securePolicy = SecureFlagPolicy.SecureOn,
    )) {
        Column(Modifier.fillMaxSize().background(Background).safeDrawingPadding().imePadding()
            .padding(horizontal = 12.dp,vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s(R.string.vnc_private),Modifier.weight(1f),style = Section,color = Ink,
                    maxLines = 1,overflow = TextOverflow.Ellipsis)
                val running = run.started && run.failure == 0
                TextButton(close) {
                    Text(s(if (running) R.string.vnc_disconnect else R.string.back),color = if (running) Red else Blue)
                }
            }
            when {
                run.failure != 0 -> Text(s(run.failure),style = Body,color = Red)
                frame != null -> VncDisplay(run,frame)
                run.started -> Text(s(R.string.connecting),style = Body,color = Muted)
                else -> VncApproval(account,pin,port) { password,input ->
                    run.start(password,input)
                    if (run.started) record(ActivityResultCode.Started)
                }
            }
        }
    }
}

@Composable
private fun VncApproval(account: String, pin: String, port: UShort, connect: (ByteArray,Boolean) -> Unit) {
    // TextFieldState is deliberately not saveable. Clear text and undo history on every exit.
    val secret = remember { TextFieldState() }
    var input by remember { mutableStateOf(false) }
    DisposableEffect(secret) { onDispose { secret.forgetSecret() } }
    val valid = vncPasswordAllowed(secret.text)
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(s(R.string.vnc_path,account,port.toInt()),style = Mono,color = Ink)
        Text(s(R.string.saved_fingerprint) + "\n" + pin,style = Mono,color = Muted)
        Text(s(R.string.vnc_explain),style = Body,color = Muted)
        Rows {
            VaultPasswordField(s(R.string.vnc_password),secret,true)
            ToggleRow(R.drawable.ic_monitor,s(R.string.vnc_control),s(R.string.vnc_control_hint),input) { input = it }
        }
        Text(s(R.string.vnc_password_hint),style = Body,color = if (!valid && secret.text.isNotEmpty()) Orange else Muted)
        BottomActions(s(if (input) R.string.vnc_start_control else R.string.vnc_start_view),{
            val value = secret.text
            if (vncPasswordAllowed(value)) {
                val bytes = ByteArray(value.length) { value[it].code.toByte() }
                secret.forgetSecret()
                connect(bytes,input)
            }
        }, enabled = valid)
    }
}
