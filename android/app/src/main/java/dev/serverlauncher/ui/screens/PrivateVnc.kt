package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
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
                    ViewerRun(owner,session,port) { !latest.covered && latest.verifiedSession === session }
                }
                VncPanel(run,account,host.info?.fingerprint.orEmpty(),
                    { ActivityLog.record(a.workspace,ActivityKind.Desktop,it) }) { open = false }
            }
        }
    }
    SectionHeader(s(R.string.vnc_external))
}

@Composable
internal fun VncPanel(
    run: ViewerRun, account: String, pin: String, record: (ActivityResultCode) -> Unit, dismiss: () -> Unit,
) = ViewerPanel(run,s(R.string.vnc_private),s(R.string.vnc_display),record,dismiss) {
    VncApproval(account,pin,run.port) { password,input ->
        run.startVnc(password,input)
        if (run.started) record(ActivityResultCode.Started)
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
