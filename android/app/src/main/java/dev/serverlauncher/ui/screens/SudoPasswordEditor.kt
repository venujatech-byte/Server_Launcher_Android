package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.VaultOwners
import dev.serverlauncher.data.accountEndpoint
import dev.serverlauncher.data.hasVerifiedRoute
import dev.serverlauncher.data.passwordBytes
import dev.serverlauncher.ui.kit.SectionHeader
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.setSudoPassword
import uniffi.server_launcher_core.sudoPasswordRemembered

private const val SUDO_PASSWORD_LIMIT = 4096 // Native single-line UTF-8 limit; never read the SSH login password.

/** Vault enrollment only. No remote action is prepared, executed or approved here. */
@Composable
internal fun SudoPasswordEditor(
    a: Actions, host: Host,
    remembered: (HostConfig,String) -> Boolean = ::sudoPasswordRemembered,
    store: (HostConfig,String,ByteArray?,Boolean) -> Unit = ::setSudoPassword,
) {
    val owner = a.connection ?: return
    val config = host.config?.copy() ?: return
    val pin = host.info?.fingerprint ?: return
    if (a.preview || a.covered || a.writeCredential == null || config.id != a.workspace ||
        owner.host.config != config || owner.host.info?.fingerprint != pin ||
        !hasVerifiedRoute(config.strict,config.address,pin)) return

    val vault by VaultLease.owners.state.collectAsState()
    if (vault.phase != VaultOwners.Phase.Open) return
    val ticket = vault.id
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val window = LocalWindowInfo.current
    key(owner,config,pin,ticket,lifecycle) {
        val latest by rememberUpdatedState(a)
        val scope = rememberCoroutineScope()
        val unlock = rememberHostUnlock(a)
        val secret = remember { TextFieldState() }
        var review by remember { mutableStateOf<Boolean?>(null) }
        var forgetting by remember { mutableStateOf(false) }
        var rememberSudo by remember { mutableStateOf(false) }
        var invalid by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var notice by remember { mutableIntStateOf(0) }
        var work by remember { mutableStateOf<Job?>(null) }

        fun owns() = scope.isActive && VaultLease.current(ticket) && !latest.preview && !latest.covered &&
            latest.workspace == config.id && latest.connection === owner && owner.host.config == config &&
            owner.host.info?.fingerprint == pin
        fun foreground(focused: Boolean) = owns() && focused && lifecycle.currentState == Lifecycle.State.RESUMED
        fun dismiss() { secret.forgetSecret(); review = null; forgetting = false; rememberSudo = false; invalid = false }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { dismiss(); work?.cancel() }
        DisposableEffect(secret) { onDispose { secret.forgetSecret() } }

        fun manage() {
            if (busy || review != null || !foreground(window.isWindowFocused)) return
            val begin = begin@{
                if (!foreground(window.isWindowFocused) || busy || review != null) return@begin
                notice = 0
                busy = true
                work = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        val found = withContext(Dispatchers.IO) { check(owns()); remembered(config,pin) }
                        if (foreground(window.isWindowFocused)) {
                            rememberSudo = found
                            review = found
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { if (owns()) notice = R.string.sudo_password_status_failed }
                    finally { busy = false }
                }
            }
            if (config.unlock) unlock(begin) else begin()
        }

        fun submit(expected: Boolean, forget: Boolean, focused: Boolean) {
            if (busy || review != expected || forget != forgetting || (forget && !expected) || (!forget && !rememberSudo) ||
                !foreground(focused)) return
            val write = latest.writeCredential ?: return
            val bytes = if (forget) null else passwordBytes(secret.text,SUDO_PASSWORD_LIMIT,Char::isISOControl)
            if (!forget && bytes == null) {
                secret.forgetSecret()
                invalid = true
                return
            }
            dismiss()
            notice = 0
            busy = true
            work = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    val job = currentCoroutineContext()
                    val saved = write {
                        job.ensureActive()
                        check(owns())
                        store(config,pin,bytes,expected)
                    }
                    if (owns()) notice = when {
                        !saved -> R.string.sudo_password_update_failed
                        forget -> R.string.sudo_password_forgotten
                        else -> R.string.sudo_password_saved
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { if (owns()) notice = R.string.sudo_password_update_failed }
                finally { bytes?.fill(0); busy = false }
            }
        }

        Spacer(Modifier.height(16.dp))
        SectionHeader(s(R.string.sudo_password_title))
        Text(s(R.string.sudo_password_scope),style = Body,color = Muted)
        TextButton(::manage,enabled = !busy && owns()) { Text(s(R.string.sudo_password_manage)) }
        if (busy) Text(s(R.string.file_busy),style = Body,color = Muted)
        else if (notice != 0) Text(s(notice),style = Body,color =
            if (notice == R.string.sudo_password_saved || notice == R.string.sudo_password_forgotten) Green else Red)

        val expected = review
        if (expected != null && owns()) AlertDialog(
            onDismissRequest = ::dismiss, properties = identityDialog,
            title = { Text(s(if (forgetting) R.string.sudo_password_forget else R.string.sudo_password_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(accountEndpoint(config.address,config.port.toInt(),config.user),style = Mono)
                    Text(pin,style = Mono)
                    Text(s(if (forgetting) R.string.sudo_password_forget_notice else R.string.sudo_password_review),style = Body)
                    if (!forgetting) {
                        val dialog = LocalWindowInfo.current
                        Row(Modifier.toggleable(
                            value = rememberSudo, enabled = dialog.isWindowFocused, role = Role.Checkbox,
                            onValueChange = { enabled ->
                                if (review == expected && foreground(dialog.isWindowFocused)) {
                                    secret.forgetSecret()
                                    invalid = false
                                    rememberSudo = enabled
                                    if (!enabled && expected) forgetting = true
                                }
                            },
                        ), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = rememberSudo, onCheckedChange = null)
                            Text(s(R.string.sudo_password_remember),style = Body)
                        }
                        if (rememberSudo) {
                            VaultPasswordField(s(R.string.sudo_password_field),secret,true,SUDO_PASSWORD_LIMIT)
                            if (invalid) Text(s(R.string.sudo_password_invalid),style = Body,color = Red)
                        }
                    }
                }
            },
            confirmButton = {
                val dialog = LocalWindowInfo.current
                val view = LocalView.current
                DisposableEffect(view) {
                    val tree = view.viewTreeObserver
                    var focused = view.hasWindowFocus()
                    val listener = ViewTreeObserver.OnWindowFocusChangeListener {
                        if (it) focused = true else if (focused) dismiss()
                    }
                    tree.addOnWindowFocusChangeListener(listener)
                    onDispose { if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener) }
                }
                val forget = forgetting
                val label = if (forget) R.string.sudo_password_confirm_forget
                    else if (expected) R.string.sudo_password_replace else R.string.sudo_password_save
                TextButton({ submit(expected,forget,dialog.isWindowFocused) },
                    enabled = dialog.isWindowFocused && (forget || (rememberSudo && secret.text.isNotEmpty()))) { Text(s(label)) }
            },
            dismissButton = { TextButton(::dismiss) { Text(s(R.string.cancel_run)) } },
        )
    }
}
