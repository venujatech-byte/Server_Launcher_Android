package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*

@Composable
internal fun VncPanel(
    run: ViewerRun, account: String, pin: String, record: (ActivityResultCode) -> Unit, dismiss: () -> Unit,
) = ViewerPanel(run,s(R.string.vnc_private),s(R.string.vnc_display),account,record,dismiss) {
    VncApproval(account,pin,run.port) { password,input,sharing ->
        run.startVnc(password,input,sharing)
        if (run.started) record(ActivityResultCode.Started)
    }
}

@Composable
private fun VncApproval(account: String, pin: String, port: UShort, connect: (ByteArray,Boolean,Boolean) -> Unit) {
    // TextFieldState is deliberately not saveable. Clear text and undo history on every exit.
    val secret = remember { TextFieldState() }
    var sharing by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf(false) }
    DisposableEffect(secret) { onDispose { secret.forgetSecret() } }
    val valid = vncPasswordAllowed(secret.text)
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(s(R.string.vnc_path,account,port.toInt()),style = Mono,color = Ink)
        Text(s(R.string.saved_fingerprint) + "\n" + pin,style = Mono,color = Muted)
        Text(s(R.string.vnc_explain),style = Body,color = Muted)
        Rows {
            VaultPasswordField(s(R.string.vnc_password),secret,true)
            ViewerInput(input) { input = it; if (!it) sharing = false }
            if (input) ClipboardOptIn(sharing) { sharing = it }
        }
        Text(s(R.string.vnc_password_hint),style = Body,color = if (!valid && secret.text.isNotEmpty()) Orange else Muted)
        BottomActions(s(if (input) R.string.vnc_start_control else R.string.vnc_start_view),{
            val value = secret.text
            if (vncPasswordAllowed(value)) {
                val bytes = ByteArray(value.length) { value[it].code.toByte() }
                secret.forgetSecret()
                connect(bytes,input,sharing)
            }
        }, enabled = valid)
    }
}
