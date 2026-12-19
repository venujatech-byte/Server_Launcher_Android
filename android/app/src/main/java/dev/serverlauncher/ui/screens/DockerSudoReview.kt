package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.accountEndpoint
import dev.serverlauncher.data.hasVerifiedRoute
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.server_launcher_core.RemoteException
import uniffi.server_launcher_core.Session

private class DockerSudoDisclosure(val ownsRead: () -> Boolean)

/** Sudo is never inferred from a generic permission or connectivity error. */
@Composable
internal fun DockerSudoReview(
    a: Actions, session: Session?, readError: Int, readRevision: Int, ownsRead: () -> Boolean, refresh: () -> Unit,
) {
    val connection = a.connection ?: return
    val config = connection.host.config?.copy() ?: return
    val pin = connection.host.info?.fingerprint ?: return
    if (session == null || a.preview || a.covered || !hasVerifiedRoute(config.strict,config.address,pin)) return
    val vault by VaultLease.owners.state.collectAsState()
    val ticket = vault.id
    val current by rememberUpdatedState(a)
    val latestError by rememberUpdatedState(readError)
    val latestRead by rememberUpdatedState(ownsRead)
    val window = LocalWindowInfo.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var remembered by remember(session,config,pin,ticket) { mutableStateOf(false) }
    var checked by remember(session,config,pin,ticket) { mutableStateOf(false) }
    var disclosure by remember(session,config,pin,ticket) { mutableStateOf<DockerSudoDisclosure?>(null) }
    var passwordRequired by remember(session,config,pin,ticket) { mutableStateOf<DockerSudoDisclosure?>(null) }
    var active by remember(session,config,pin,ticket) { mutableStateOf<Job?>(null) }
    // A failed review describes this inventory read, not the next one after Refresh.
    var failure by remember(session,config,pin,ticket,readRevision) { mutableIntStateOf(0) }
    fun owned() = scope.isActive && VaultLease.current(ticket) && !current.preview && !current.covered &&
        !current.deviceWorkspace && current.workspace == config.id && current.connection === connection &&
        current.verifiedSession === session && connection.host.config == config &&
        connection.host.info?.fingerprint == pin
    fun foreground(focused: Boolean = window.isWindowFocused && view.hasWindowFocus()) =
        owned() && lifecycle.currentState == Lifecycle.State.RESUMED && focused
    fun socketDenied() = owned() && latestRead() && latestError == R.string.engine_docker_socket_denied
    fun reviewedPasswordRequired() = socketDenied() && passwordRequired?.ownsRead?.invoke() == true
    fun offered() = !remembered && socketDenied() && !reviewedPasswordRequired()
    fun currentReview(token: DockerSudoDisclosure) = disclosure === token && token.ownsRead() && offered()
    fun passwordEligible() = reviewedPasswordRequired() ||
        (owned() && latestRead() && latestError == R.string.engine_docker_sudo_password_required)
    fun dismiss(token: DockerSudoDisclosure) { if (disclosure === token) disclosure = null }
    fun stop() {
        disclosure = null
        passwordRequired = null
        val previous = active
        active = null
        previous?.cancel()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { stop() }
    DisposableEffect(session,config,pin,ticket) { onDispose { stop() } }
    LaunchedEffect(session,config,pin,ticket) {
        try {
            val enabled = withContext(Dispatchers.IO) { session.dockerReadSudoRemembered() }
            if (owned()) {
                remembered = enabled
                checked = true
            }
        } catch (_: RemoteException) { /* Keep the unapproved baseline. */ }
    }
    LaunchedEffect(readError,readRevision) {
        disclosure?.let { if (!currentReview(it)) dismiss(it) }
        if (!reviewedPasswordRequired()) passwordRequired = null
    }
    fun apply(token: DockerSudoDisclosure?, focused: () -> Boolean) {
        fun eligible() = foreground(focused()) && (if (token != null) currentReview(token) else remembered)
        if (active != null || !eligible()) return
        failure = 0
        passwordRequired = null
        val task = scope.launch(start = CoroutineStart.LAZY) {
            val running = coroutineContext[Job]
            fun currentWork() = isActive && active === running &&
                (if (token == null) owned() else token.ownsRead() && socketDenied())
            try {
                if (active !== running || !isActive || !eligible()) return@launch
                token?.let(::dismiss)
                val enabled = if (token != null) session.approveDockerReadSudo() else {
                    withContext(Dispatchers.IO) { session.forgetDockerReadSudo() }
                    false
                }
                if (currentWork()) { remembered = enabled; refresh() }
            } catch (e: CancellationException) {
                throw e
            } catch (error: RemoteException) {
                if (currentWork()) {
                    if (token != null && error is RemoteException.DockerSudoPasswordRequired)
                        passwordRequired = token
                    else failure = if (token != null) R.string.engine_sudo_unavailable else R.string.engine_sudo_forget_failed
                }
            } finally { if (active === running) active = null }
        }
        active = task
        task.start()
    }
    val review = disclosure?.takeIf(::currentReview)
    if (review != null) AlertDialog(
        onDismissRequest = { dismiss(review) },
        properties = identityDialog,
        title = { Text(s(R.string.engine_review_sudo_title)) },
        text = {
            Column {
                Text(accountEndpoint(config.address,config.port.toInt(),config.user),style = Mono)
                Text(s(R.string.engine_review_sudo_body),style = Body)
            }
        },
        confirmButton = {
            val dialog = LocalWindowInfo.current
            val dialogView = LocalView.current
            DisposableEffect(dialogView,review) {
                val tree = dialogView.viewTreeObserver
                var focused = dialogView.hasWindowFocus()
                val listener = ViewTreeObserver.OnWindowFocusChangeListener {
                    if (it) focused = true else if (focused) dismiss(review)
                }
                tree.addOnWindowFocusChangeListener(listener)
                onDispose { if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener) }
            }
            TextButton({ apply(review) { dialog.isWindowFocused && dialogView.hasWindowFocus() } },
                enabled = active == null) { Text(s(R.string.engine_try_sudo)) }
        },
        dismissButton = { TextButton({ dismiss(review) }) { Text(s(R.string.cancel_run)) } },
    )
    if (active != null) Text(s(R.string.engine_sudo_working),Modifier.padding(vertical = 4.dp),style = Body,color = Muted)
    val notice = if (reviewedPasswordRequired()) R.string.engine_docker_sudo_password_required else failure
    if (notice != 0) Text(s(notice),Modifier.padding(vertical = 4.dp),style = Body,color = Red)
    if (remembered) {
        Text(s(R.string.engine_remembered_sudo),style = Body,color = Muted)
        TextButton({ apply(null) { window.isWindowFocused && view.hasWindowFocus() } },
            enabled = active == null) { Text(s(R.string.engine_forget_sudo)) }
    } else if (offered()) {
        TextButton({
            if (active == null && disclosure == null && foreground() && offered())
                disclosure = DockerSudoDisclosure(ownsRead)
        },enabled = active == null) { Text(s(R.string.engine_review_sudo)) }
    }
    if (checked && passwordEligible()) key(readRevision) {
        // A pending password review belongs to this read, not the next matching denial.
        DockerSudoPasswordTest(a,session,enabled = active == null && review == null,
            eligible = { ownsRead() && passwordEligible() })
    }
}
