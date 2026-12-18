package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.accountEndpoint
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.server_launcher_core.RemoteException
import uniffi.server_launcher_core.Session

/** Sudo is never inferred from a generic permission or connectivity error. */
@Composable
internal fun DockerSudoReview(a: Actions, session: Session?, readError: Int, refresh: () -> Unit) {
    val connection = a.connection ?: return
    val config = connection.host.config ?: return
    if (session == null || a.preview || a.covered) return
    val current by rememberUpdatedState(a)
    val window = LocalWindowInfo.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var remembered by remember(session) { mutableStateOf(false) }
    var checked by remember(session) { mutableStateOf(false) }
    var show by remember(session) { mutableStateOf(false) }
    var active by remember(session) { mutableStateOf<Job?>(null) }
    var failure by remember(session) { mutableIntStateOf(0) }
    val pin = connection.host.info?.fingerprint
    fun owned() = !current.preview && !current.covered &&
        current.workspace == config.id && current.connection === connection && current.verifiedSession === session &&
        connection.host.config == config && connection.host.info?.fingerprint == pin
    fun foreground(focused: Boolean = window.isWindowFocused) =
        owned() && lifecycle.currentState == Lifecycle.State.RESUMED && focused
    val stop = { show = false; active?.cancel(); Unit }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { stop() }
    DisposableEffect(session) { onDispose { stop() } }
    LaunchedEffect(session) {
        try {
            val enabled = withContext(Dispatchers.IO) { session.dockerReadSudoRemembered() }
            if (owned()) {
                remembered = enabled
                checked = true
            }
        } catch (_: RemoteException) { /* Keep the unapproved baseline. */ }
    }
    fun apply(enable: Boolean, focused: Boolean) {
        if (active != null || !foreground(focused)) return
        show = false
        failure = 0
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val enabled = if (enable) session.approveDockerReadSudo() else {
                    withContext(Dispatchers.IO) { session.forgetDockerReadSudo() }
                    false
                }
                if (owned()) { remembered = enabled; refresh() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: RemoteException) {
                if (owned()) failure = if (enable) R.string.engine_sudo_unavailable else R.string.engine_sudo_forget_failed
            } finally { active = null }
        }
        active = task
        task.start()
    }
    if (show && owned()) AlertDialog(
        onDismissRequest = { show = false },
        properties = identityDialog,
        title = { Text(s(R.string.engine_review_sudo)) },
        text = {
            Column {
                Text(accountEndpoint(config.address,config.port.toInt(),config.user),style = Mono)
                Text(s(R.string.engine_review_sudo_body),style = Body)
            }
        },
        confirmButton = {
            val dialog = LocalWindowInfo.current
            TextButton({ apply(true,dialog.isWindowFocused) }) { Text(s(R.string.engine_try_sudo)) }
        },
        dismissButton = { TextButton({ show = false }) { Text(s(R.string.cancel_run)) } },
    )
    if (active != null) Text(s(R.string.engine_sudo_working),Modifier.padding(vertical = 4.dp),style = Body,color = Muted)
    if (failure != 0) Text(s(failure),Modifier.padding(vertical = 4.dp),style = Body,color = Red)
    if (remembered) {
        Text(s(R.string.engine_remembered_sudo),style = Body,color = Muted)
        TextButton({ apply(false,window.isWindowFocused) },enabled = active == null) { Text(s(R.string.engine_forget_sudo)) }
    } else if (readError == R.string.engine_docker_socket_denied) {
        TextButton({ if (foreground()) show = true },enabled = active == null) { Text(s(R.string.engine_review_sudo)) }
        if (checked) DockerSudoPasswordTest(a,session,enabled = active == null && !show)
    }
}
