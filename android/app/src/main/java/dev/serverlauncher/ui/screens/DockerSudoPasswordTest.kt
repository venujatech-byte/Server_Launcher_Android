package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.SSH_PASSWORD_LIMIT
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.VaultOwners
import dev.serverlauncher.data.accountEndpoint
import dev.serverlauncher.data.hasVerifiedRoute
import dev.serverlauncher.data.passwordBytes
import dev.serverlauncher.ui.kit.SegmentedTabs
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.DockerSudoProbe
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.RemoteException
import uniffi.server_launcher_core.Session
import uniffi.server_launcher_core.SavedDockerSudoTest

/** Only offered below the normal passwordless review after the real Docker socket denial. */
@Composable
internal fun DockerSudoPasswordTest(
    a: Actions, session: Session, enabled: Boolean, eligible: () -> Boolean = { true },
) {
    val owner = a.connection ?: return
    val config = owner.host.config?.copy() ?: return
    val pin = owner.host.info?.fingerprint ?: return
    val vault by VaultLease.owners.state.collectAsState()
    if (vault.phase != VaultOwners.Phase.Open || !hasVerifiedRoute(config.strict,config.address,pin)) return
    val ticket = vault.id
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val window = LocalWindowInfo.current
    val view = LocalView.current
    key(owner,config,pin,session,ticket,lifecycle) {
        val latest by rememberUpdatedState(a)
        val available by rememberUpdatedState(enabled)
        val latestEligible by rememberUpdatedState(eligible)
        val unlock = rememberHostUnlock(a)
        val scope = rememberCoroutineScope()
        var show by remember { mutableStateOf(false) }
        fun owns() = scope.isActive && available && latestEligible() && VaultLease.current(ticket) &&
            !latest.preview && !latest.covered && !latest.deviceWorkspace &&
            latest.workspace == config.id && latest.connection === owner && latest.verifiedSession === session &&
            owner.host.config == config && owner.host.info?.fingerprint == pin
        fun resumed() = owns() && lifecycle.currentState == Lifecycle.State.RESUMED
        val current = owns()
        LaunchedEffect(current) { if (!current) show = false }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { show = false }

        TextButton({
            if (!show && resumed() && window.isWindowFocused && view.hasWindowFocus()) {
                val open: () -> Unit = { if (resumed()) show = true }
                if (config.unlock) unlock(open) else open()
            }
        },enabled = current) { Text(s(R.string.engine_sudo_password_review)) }
        if (show && current) DockerPasswordDialog(config,pin,session,::resumed) { show = false }
    }
}

@Composable
private fun DockerPasswordDialog(
    config: HostConfig, pin: String, session: Session,
    current: () -> Boolean, dismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(current)
    val secret = remember { TextFieldState() }
    var saved by remember { mutableStateOf<SavedDockerSudoTest?>(null) }
    var useSaved by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableIntStateOf(0) }
    var retired by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<ByteArray?>(null) }
    var work by remember { mutableStateOf<Job?>(null) }

    fun retire() {
        if (retired) return
        retired = true
        secret.forgetSecret()
        work?.cancel()
        saved?.close()
        saved = null
        pending?.fill(0)
        pending = null
    }
    fun close() { retire(); dismiss() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { close() }
    DisposableEffect(Unit) { onDispose { retire() } }
    LaunchedEffect(Unit) {
        var prepared: SavedDockerSudoTest? = null
        try {
            withContext(Dispatchers.IO) { prepared = session.prepareSavedDockerSudoTest(config,pin) }
            if (!retired && latest()) {
                saved = prepared
                prepared = null
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Still permit a separately typed temporary password. */ }
        finally { prepared?.close() }
    }

    fun test(focused: () -> Boolean) {
        fun active() = !retired && latest() && focused()
        if (busy || result != 0 || !active()) return
        val approval = if (useSaved) (saved ?: return) else null
        val bytes = if (approval != null) null else passwordBytes(secret.text,SSH_PASSWORD_LIMIT,Char::isISOControl)
        secret.forgetSecret()
        if (!useSaved && bytes == null) {
            invalid = true
            return
        }
        invalid = false
        if (approval != null) saved = null // The running test now owns the one-use handle.
        pending = bytes
        busy = true
        work = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                if (!active()) return@launch
                val outcome = if (approval != null) approval.run() else session.testDockerSudoPassword(checkNotNull(bytes))
                ensureActive()
                if (active()) result = when (outcome) {
                    DockerSudoProbe.DIRECT -> R.string.engine_sudo_password_direct
                    DockerSudoProbe.WITHOUT_PASSWORD -> R.string.engine_sudo_password_not_needed
                    DockerSudoProbe.WITH_PASSWORD -> R.string.engine_sudo_password_confirmed
                }
            } catch (e: CancellationException) { throw e }
            catch (_: RemoteException.Locked) { if (active()) result = R.string.engine_sudo_password_locked }
            catch (_: RemoteException.Trust) {
                if (active()) result = if (approval != null) R.string.engine_sudo_password_review_expired
                    else R.string.engine_sudo_password_failed
            }
            catch (_: Exception) { if (active()) result = R.string.engine_sudo_password_failed }
            finally {
                approval?.close()
                bytes?.fill(0)
                pending = null
                busy = false
            }
        }
    }

    AlertDialog(onDismissRequest = ::close,properties = identityDialog,
        title = { Text(s(R.string.engine_sudo_password_review)) },
        text = {
            val window = LocalWindowInfo.current
            val view = LocalView.current
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(accountEndpoint(config.address,config.port.toInt(),config.user),style = Mono)
                Text(pin,style = Mono)
                Text(s(R.string.engine_sudo_password_explain),style = Body)
                if (result != 0) Text(s(result),style = Body,color = Ink)
                else if (busy) Text(s(R.string.engine_sudo_working),style = Body,color = Muted)
                else {
                    if (saved != null) SegmentedTabs(listOf(s(R.string.engine_sudo_password_temporary),
                        s(R.string.engine_sudo_password_saved)),if (useSaved) 1 else 0) { choice ->
                        if (latest() && !retired && !busy && result == 0 && window.isWindowFocused &&
                            view.hasWindowFocus() && useSaved != (choice == 1)) {
                            useSaved = choice == 1
                            secret.forgetSecret()
                            invalid = false
                        }
                    }
                    if (!useSaved) {
                        VaultPasswordField(s(R.string.engine_sudo_password_field),secret,window.isWindowFocused,SSH_PASSWORD_LIMIT)
                        if (invalid) Text(s(R.string.sudo_password_invalid),style = Body,color = Red)
                    }
                }
            }
        },
        confirmButton = {
            val window = LocalWindowInfo.current
            val view = LocalView.current
            DisposableEffect(view) {
                val tree = view.viewTreeObserver
                var focused = view.hasWindowFocus()
                val listener = ViewTreeObserver.OnWindowFocusChangeListener {
                    if (it) focused = true else if (focused) close()
                }
                tree.addOnWindowFocusChangeListener(listener)
                onDispose { if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener) }
            }
            if (result == 0 && !busy) TextButton({ test { window.isWindowFocused && view.hasWindowFocus() } },
                enabled = window.isWindowFocused && (if (useSaved) saved != null else secret.text.isNotEmpty())) {
                Text(s(R.string.engine_sudo_password_test))
            }
        },
        dismissButton = { TextButton(::close) { Text(s(if (result != 0) R.string.engine_sudo_password_close else R.string.cancel_run)) } },
    )
}
