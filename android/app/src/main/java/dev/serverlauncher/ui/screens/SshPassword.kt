package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.theme.*
import dev.serverlauncher.ui.nav.Actions
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.Session
import uniffi.server_launcher_core.VaultException

/** Unlock before prompting. No secret travels through navigation, account settings or device auth. */
@Composable
internal fun rememberSshPassword(
    a: Actions, available: Boolean,
    save: ((HostConfig, String, ByteArray) -> Unit)? = null,
    authenticate: suspend (HostConfig, String, ByteArray) -> Session,
): () -> Unit {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val unlock = rememberHostUnlock(a)
    val scope = rememberCoroutineScope()
    val connection = a.connection
    val config = connection?.host?.config
    val pin = connection?.host?.info?.fingerprint
    val write = a.writeCredential
    val canSave = write != null && save != null && connection?.host?.identity?.hasPassword != true
    val context = LocalContext.current
    val eligible = available && !a.preview && !a.covered && connection != null && config != null &&
        config.id == a.workspace && connection.host.id == a.workspace &&
        config.passwordAuth && hasVerifiedRoute(config.strict, config.address, pin)
    val current by rememberUpdatedState(connection.takeIf { eligible })
    var show by remember(connection, eligible) { mutableStateOf(false) }
    fun active() = scope.isActive && lifecycle.currentState == Lifecycle.State.RESUMED &&
        connection != null && current === connection && !connection.busy && connection.session?.connected() != true

    if (show && connection != null && config != null) {
        val secret = remember { TextFieldState() }
        var invalid by remember { mutableStateOf(false) }
        fun dismiss() { secret.forgetSecret(); show = false }
        DisposableEffect(secret) { onDispose { secret.forgetSecret() } }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { dismiss() }
        fun saveFailed() {
            android.widget.Toast.makeText(context,R.string.ssh_vault_save_failed,android.widget.Toast.LENGTH_LONG).show()
        }
        fun submit(rememberPassword: Boolean) {
            if (!show || !active() || rememberPassword && !canSave) return dismiss()
            val bytes = sshPasswordBytes(secret.text)
            secret.forgetSecret()
            if (bytes == null) { invalid = true; return }
            show = false
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    if (rememberPassword) {
                        val job = currentCoroutineContext()
                        val saved = checkNotNull(write).invoke {
                            job.ensureActive()
                            checkNotNull(save).invoke(config,checkNotNull(pin),bytes)
                        }
                        if (!saved) saveFailed()
                    } else connection.load(refresh = true, unlocked = config.unlock) { target, fingerprint ->
                        try { authenticate(target, fingerprint, bytes) } finally { bytes.fill(0) }
                    }
                } catch (_: VaultException) { saveFailed() }
                finally { bytes.fill(0) } // Also clear on a refused or cancelled handoff.
            }
        }
        AlertDialog(onDismissRequest = ::dismiss, properties = identityDialog,
            title = { Text(s(R.string.ssh_enter_password)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(accountEndpoint(config.address, config.port.toInt(), config.user), style = Mono)
                    Text(s(if (config.unlock) R.string.ssh_once_locked else R.string.ssh_once), style = Body)
                    VaultPasswordField(s(R.string.ssh_password_field), secret, true, SSH_PASSWORD_LIMIT)
                    if (invalid) Text(s(R.string.ssh_password_invalid), style = Body, color = Red)
                    if (canSave) {
                        Text(s(R.string.ssh_vault_save_notice),style = Body)
                        TextButton({ submit(true) },enabled = secret.text.isNotEmpty()) { Text(s(R.string.ssh_vault_save)) }
                    }
                }
            },
            dismissButton = { TextButton(::dismiss) { Text(s(R.string.cancel_run)) } },
            confirmButton = {
                TextButton({ submit(false) }, enabled = secret.text.isNotEmpty()) { Text(s(R.string.ssh_once_connect)) }
            })
    }
    return {
        if (active()) {
            val open: () -> Unit = { if (active()) show = true }
            if (config?.unlock == true) unlock(open) else open()
        }
    }
}
