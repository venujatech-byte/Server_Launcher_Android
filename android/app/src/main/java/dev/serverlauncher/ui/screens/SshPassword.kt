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
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.theme.*
import dev.serverlauncher.ui.nav.Actions
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.Session

/** Unlock before prompting. No secret travels through navigation, account settings or device auth. */
@Composable
internal fun rememberSshPassword(
    a: Actions, available: Boolean, authenticate: suspend (HostConfig, String, ByteArray) -> Session,
): () -> Unit {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val unlock = rememberHostUnlock(a)
    val scope = rememberCoroutineScope()
    val connection = a.connection
    val config = connection?.host?.config
    val eligible = available && !a.preview && !a.covered && connection != null && config != null &&
        config.id == a.workspace && connection.host.id == a.workspace &&
        config.passwordAuth && hasVerifiedRoute(config.strict, config.address, connection.host.info?.fingerprint)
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
        fun submit() {
            if (!show || !active()) return dismiss()
            val bytes = sshPasswordBytes(secret.text)
            secret.forgetSecret()
            if (bytes == null) { invalid = true; return }
            show = false
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    connection.load(refresh = true, unlocked = config.unlock) { target, pin ->
                        try { authenticate(target, pin, bytes) } finally { bytes.fill(0) }
                    }
                } finally { bytes.fill(0) } // Also clear on a refused or cancelled handoff.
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
                }
            },
            dismissButton = { TextButton(::dismiss) { Text(s(R.string.cancel_run)) } },
            confirmButton = {
                TextButton(::submit, enabled = secret.text.isNotEmpty()) { Text(s(R.string.ssh_once_connect)) }
            })
    }
    return {
        if (active()) {
            val open: () -> Unit = { if (active()) show = true }
            if (config?.unlock == true) unlock(open) else open()
        }
    }
}
