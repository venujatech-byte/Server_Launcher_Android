package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.serverlauncher.R
import dev.serverlauncher.data.groupedFingerprint
import dev.serverlauncher.data.rdpFingerprint
import dev.serverlauncher.ui.kit.FieldRow
import dev.serverlauncher.ui.kit.Rows
import dev.serverlauncher.ui.kit.SectionHeader
import dev.serverlauncher.ui.kit.SegmentedTabs
import dev.serverlauncher.ui.theme.Body
import dev.serverlauncher.ui.theme.Green
import dev.serverlauncher.ui.theme.Mono
import dev.serverlauncher.ui.theme.Muted
import dev.serverlauncher.ui.theme.Red
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.RdpSecurity
import uniffi.server_launcher_core.RemoteException
import uniffi.server_launcher_core.Session

/** One foreground check at a time. Transport, VNC password and viewer actions are distinct. */
@Composable
internal fun DesktopTransportCheck(
    target: DesktopServiceTarget, session: Session?, ready: Boolean, account: String, sshPin: String?,
    onHandshake: (DesktopHandshake) -> Unit, foreground: () -> Boolean,
) = key(target,session) {
    val currentForeground by rememberUpdatedState(foreground)
    val publishHandshake by rememberUpdatedState(onHandshake)
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val secret = remember { TextFieldState() }
    var vncReview by remember { mutableStateOf(false) }
    var checkingPassword by remember { mutableStateOf(false) }
    var entered by remember { mutableStateOf("") }
    var showReview by remember { mutableStateOf(false) }
    var security by remember { mutableStateOf(RdpSecurity.NLA) }
    var work by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableIntStateOf(0) }
    val pin = remember(entered) { rdpFingerprint(entered) }
    fun clear() {
        val task = work
        work = null
        task?.cancel()
        entered = ""
        secret.forgetSecret()
        vncReview = false
        checkingPassword = false
        showReview = false
        security = RdpSecurity.NLA
        status = 0
    }
    LaunchedEffect(ready) { if (!ready) clear() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { clear() }
    DisposableEffect(view,secret) {
        val tree = view.viewTreeObserver
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { if (!it) clear() }
        tree.addOnWindowFocusChangeListener(listener)
        onDispose {
            if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener)
            clear()
        }
    }

    fun test(certificate: ByteArray? = null, password: ByteArray? = null) {
        val verified = session
        if (verified == null || !ready || work != null || !currentForeground() ||
            (target.rdp && (certificate == null || password != null)) ||
            (!target.rdp && (certificate != null || (password != null && (!vncReview || sshPin == null))))) {
            password?.fill(0)
            return
        }
        val mode = security
        val approved = certificate?.copyOf()
        entered = ""
        secret.forgetSecret()
        vncReview = false
        checkingPassword = password != null
        showReview = false
        status = 0
        val transportOnly = password == null
        if (transportOnly) publishHandshake(DesktopHandshake.Checking)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val token = coroutineContext[Job]
            try {
                if (!isActive || work !== token || !currentForeground()) return@launch
                if (approved != null) verified.testRdpTransport(approved,mode)
                else if (password != null) verified.testVncLogin(target.port,password)
                else verified.testVncTransport(target.port)
                if (isActive && work === token && currentForeground()) {
                    status = when {
                        password != null -> R.string.manager_vnc_login_test_ok
                        target.rdp -> R.string.manager_transport_rdp_ok
                        else -> R.string.manager_transport_vnc_ok
                    }
                    if (transportOnly) publishHandshake(DesktopHandshake.Matched)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (changed: RemoteException.Trust) {
                if (isActive && work === token && currentForeground()) {
                    status = if (target.rdp) R.string.manager_transport_rdp_trust else R.string.manager_transport_vnc_trust
                    if (transportOnly) publishHandshake(DesktopHandshake.Unavailable)
                }
            } catch (_: Exception) {
                if (isActive && work === token && currentForeground()) {
                    status = if (password != null) R.string.manager_vnc_login_test_failed else R.string.manager_transport_failed
                    if (transportOnly) publishHandshake(DesktopHandshake.Unavailable)
                }
            } finally {
                if (work === token) work = null
            }
        }
        // Also clear on cancellation before a lazy coroutine reaches its body.
        job.invokeOnCompletion { password?.fill(0); approved?.fill(0) }
        work = job
        job.start()
    }
    SectionHeader(s(R.string.manager_transport_title))
    Text(s(R.string.manager_transport_scope),style = Body,color = Muted)
    if (target.rdp && showReview && ready) {
        val nla = security == RdpSecurity.NLA
        SegmentedTabs(listOf(s(R.string.rdp_nla_label),s(R.string.rdp_xrdp_label)),if (nla) 0 else 1) {
            security = if (it == 0) RdpSecurity.NLA else RdpSecurity.XRDP_TLS
            status = 0
            entered = ""
        }
        Text(s(R.string.rdp_identity),style = Body,color = Muted)
        Rows { FieldRow(s(R.string.rdp_sha256),entered,last = true,onValue = { entered = it.take(96) }) }
        if (pin != null) Text(groupedFingerprint(pin),style = Mono,color = Muted)
        else Text(s(R.string.rdp_format),style = Body,color = Muted)
        TextButton({ if (pin != null) test(pin) },enabled = pin != null && work == null) {
            Text(s(R.string.manager_transport_confirm_pin))
        }
        TextButton(::clear) { Text(s(R.string.cancel_run)) }
    } else if (!vncReview) {
        TextButton({
            if (currentForeground()) {
                if (target.rdp) {
                    publishHandshake(DesktopHandshake.NotTested)
                    showReview = true
                } else test()
            }
        },enabled = ready && work == null) {
            Text(s(R.string.manager_transport_title))
        }
    }
    if (!target.rdp && sshPin != null) {
        if (ready && vncReview) {
            val valid = vncPasswordAllowed(secret.text)
            Text(s(R.string.manager_vnc_login_test_review),style = Body,color = Muted)
            Text(s(R.string.vnc_path,account,target.port.toInt()),style = Mono,color = Muted)
            Text(s(R.string.saved_fingerprint) + " " + sshPin,style = Mono,color = Muted)
            Rows { VaultPasswordField(s(R.string.vnc_password),secret,true,maxLength = 9) }
            if (!valid && secret.text.isNotEmpty()) Text(s(R.string.vnc_password_hint),style = Body,color = Muted)
            TextButton({
                val value = secret.text
                if (vncPasswordAllowed(value) && currentForeground()) {
                    test(password = ByteArray(value.length) { value[it].code.toByte() })
                }
            },enabled = valid && work == null) { Text(s(R.string.manager_vnc_login_test_confirm)) }
            TextButton(::clear) { Text(s(R.string.cancel_run)) }
        } else {
            TextButton({
                if (currentForeground()) { vncReview = true; status = 0 }
            },enabled = ready && work == null) { Text(s(R.string.manager_vnc_login_test_title)) }
        }
    }
    if (ready && work != null) Text(s(if (checkingPassword) R.string.manager_vnc_login_test_working
        else R.string.manager_transport_working),style = Body,color = Muted)
    if (ready && status != 0) {
        val success = status == R.string.manager_transport_vnc_ok || status == R.string.manager_transport_rdp_ok ||
            status == R.string.manager_vnc_login_test_ok
        Text(s(status),style = Body,color = if (success) Green else Red)
    }
}
