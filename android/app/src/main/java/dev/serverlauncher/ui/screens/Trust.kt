package dev.serverlauncher.ui.screens

import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.endpointLabel
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.HostKey

@Composable
fun Trust(a: Actions, name: String, address: String, port: Int, user: String, fingerprint: String,
          key: HostKey? = null, back: () -> Unit = a.back, accept: (Boolean) -> Unit = { back() }) {
    val context = LocalContext.current
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        val acquired = window != null && (window.attributes.flags and FLAG_SECURE) == 0
        if (acquired) window?.addFlags(FLAG_SECURE)
        onDispose { if (acquired) window?.clearFlags(FLAG_SECURE) }
    }
    BackHandler(onBack = back)
    var confirm by remember(address, port, fingerprint, key?.previous) { mutableStateOf(false) }
    val changed = key?.previous != null && key.previous != fingerprint
    val matched = key?.previous == fingerprint
    val tone = if (changed) Tone.Danger else if (matched) Tone.Good else Tone.Warn
    val status = s(if (changed) R.string.key_changed else if (matched) R.string.confirmed_key else R.string.not_trusted)
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
        title = { Text(s(if (changed) R.string.replace_key else R.string.verify_host)) },
        text = { Text((if (changed) s(R.string.replace_warning,name) else s(R.string.compare)) +
            "\n\n" + endpointLabel(address,port) + "\n" + fingerprint) },
        dismissButton = { TextButton({ confirm = false }) { Text(s(R.string.cancel_run)) } },
        confirmButton = { TextButton({ confirm = false; accept(changed) }) {
            Text(s(if (changed) R.string.replace_key else R.string.fingerprint_compared), color = if (changed) Red else Blue)
        } })
    ScreenScaffold(s(R.string.verify_host),s(R.string.identity_crumb),back,
        actions = { if (key == null) BottomActions(s(R.string.back),back)
        else BottomActions(s(if (changed) R.string.replace_key else if (matched) R.string.save_host else R.string.trust_save),
            { if (!matched) confirm = true else accept(false) },s(R.string.cancel_run),back,changed,R.drawable.ic_check) }) {
        if (changed) InfoBanner(Tone.Danger,status,s(R.string.replace_warning,name),R.drawable.ic_triangle_alert)
        else Card {
            ListRow(R.drawable.ic_shield,s(if (matched) R.string.verified else R.string.first_connection),
                s(R.string.address,address,port),tone,large = true) {
                StatusChip(key?.let { s(R.string.latency_ms,it.latencyMs.toLong()) } ?: s(R.string.review),tone)
            }
        }
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.fingerprint))
        MonoBlock(key?.algorithm ?: s(R.string.ed_sample),fingerprint.chunked(26)) {
            context.getSystemService(android.content.ClipboardManager::class.java)
                ?.setPrimaryClip(android.content.ClipData.newPlainText(null,fingerprint))
        }
        if (changed) {
            Text(s(R.string.previous_key),color = Muted,style = Body)
            Text(key?.previous.orEmpty(),color = Red,style = Mono)
        }
        Spacer(Modifier.height(18.dp))
        KeyValueCard(s(R.string.hostname) to endpointLabel(address,port),s(R.string.account) to user,
            s(R.string.key_status) to if (changed) s(R.string.unchecked) else status,highlight = tone)
        Spacer(Modifier.height(18.dp))
        InfoBanner(tone,s(R.string.verify_before),s(R.string.compare),R.drawable.ic_triangle_alert)
    }
}
