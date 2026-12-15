package dev.serverlauncher.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import android.net.Uri
import uniffi.server_launcher_core.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

@Composable
fun Ssh(a: Actions, host: Host?, config: HostConfig, update: (HostConfig) -> Unit) {
    val password = config.passwordAuth
    val strict = config.strict
    val intervals = listOf(0,15,30,60,120)
    val index = intervals.indexOf(config.keepalive.toInt())
    SectionHeader(s(R.string.authentication))
    Rows {
        FieldRow(s(R.string.method),s(if (password) R.string.password else R.string.ssh_key),
            onClick = { update(config.copy(passwordAuth = !password)) }) { Glyph(R.drawable.ic_chevron_down,Blue) }
        IdentityField(a,host,password)
        FieldRow(s(R.string.keepalive),if (index == 0) s(R.string.off) else s(R.string.seconds,intervals[index]),
            last = true,onClick = { update(config.copy(keepalive = intervals[(index + 1) % intervals.size].toUShort())) }) { Glyph(R.drawable.ic_chevron_down,Blue) }
    }
    Spacer(Modifier.height(18.dp))
    Rows {
        ToggleRow(R.drawable.ic_shield,s(R.string.check_key),s(R.string.reject_key),strict) { update(config.copy(strict = it)) }
        ToggleRow(R.drawable.ic_lock,s(R.string.require_unlock),s(R.string.before_loading),config.unlock) { update(config.copy(unlock = it)) }
    }
    Spacer(Modifier.height(18.dp))
    if (strict) InfoBanner(Tone.Good,s(R.string.keep_private),s(R.string.trusted_channel))
    else InfoBanner(Tone.Danger,s(R.string.unchecked),s(R.string.trusted_channel))
}

@Composable
private fun IdentityField(a: Actions, host: Host?, password: Boolean) {
    val context = LocalContext.current
    val identity = host?.identity
    val publicKey = identity?.publicKey
    var show by remember { mutableStateOf(false) }
    var encrypted by remember { mutableStateOf<Uri?>(null) }
    fun importFile(uri: Uri, pass: Uri? = null) {
        if (host != null) a.identity {
            require(uri.scheme == "content" && (pass == null || pass.scheme == "content"))
            val resolver = context.contentResolver
            checkNotNull(resolver.openFileDescriptor(uri,"r")).use { file ->
                pass?.let { checkNotNull(resolver.openFileDescriptor(it,"r")) }.use {
                    importIdentity(host.id,file.fd,password,it?.fd)
                }
            }
        }
    }
    val picker = rememberLauncherForActivityResult(OpenDocument()) { it?.let { uri -> importFile(uri) } }
    val keyPicker = rememberLauncherForActivityResult(OpenDocument()) { encrypted = it }
    val passPicker = rememberLauncherForActivityResult(OpenDocument()) { pass ->
        if (pass != null) encrypted?.let { importFile(it,pass) }
        encrypted = null
    }
    if (encrypted != null) AlertDialog(onDismissRequest = { encrypted = null },
        properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
        title = { Text(s(R.string.passphrase_file)) }, text = { Text(s(R.string.import_notice)) },
        dismissButton = { TextButton({ encrypted = null }) { Text(s(R.string.cancel_run)) } },
        confirmButton = { TextButton({ passPicker.launch(arrayOf("*/*")) }) { Text(s(R.string.open)) } })
    val label = when {
        password && identity?.hasPassword == true -> s(R.string.password_saved)
        !password && host != null && (publicKey != null || a.preview) -> s(R.string.key_label,host.name)
        host == null -> s(R.string.save_first)
        else -> s(R.string.choose_identity)
    }
    FieldRow(s(R.string.identity),label,onClick = {
        if (a.preview) a.go(Page.Placeholder) else if (host != null) show = true
    }) { Glyph(R.drawable.ic_key,Blue) }
    if (show && host != null) AlertDialog(onDismissRequest = { show = false },
        properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
        title = { Text(s(R.string.identity)) },
        text = {
            Column {
                if (!password && publicKey != null) {
                    Text(identity?.fingerprint.orEmpty(),style = Mono)
                    TextButton({
                        context.getSystemService(android.content.ClipboardManager::class.java)
                            ?.setPrimaryClip(android.content.ClipData.newPlainText(null,publicKey))
                        show = false
                    }) { Text(s(R.string.copy_key)) }
                } else if (password && identity?.hasPassword == true) Text(s(R.string.password_saved))
                else {
                    if (!password) TextButton({
                        show = false
                        a.identity { generateKey(host.id) }
                    }) { Text(s(R.string.create_key)) }
                    TextButton({ show = false; picker.launch(arrayOf("*/*")) }) {
                        Text(s(if (password) R.string.import_password else R.string.import_key))
                    }
                    if (!password) TextButton({ show = false; keyPicker.launch(arrayOf("*/*")) }) {
                        Text(s(R.string.encrypted_key))
                    }
                    Text(s(R.string.import_notice),style = Body)
                }
            }
        },
        confirmButton = { TextButton({ show = false }) { Text(s(R.string.cancel_run)) } })
}
