package dev.serverlauncher.ui.screens

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource as s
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
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.RdpSecurity
import uniffi.server_launcher_core.RemoteException
import uniffi.server_launcher_core.Session

/** One explicit transport check only. Opening the viewer and login are separate. */
@Composable
internal fun DesktopTransportCheck(
    target: DesktopServiceTarget, session: Session?, ready: Boolean, foreground: () -> Boolean,
) = key(target,session) {
    val currentForeground by rememberUpdatedState(foreground)
    val scope = rememberCoroutineScope()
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
        showReview = false
        security = RdpSecurity.NLA
        status = 0
    }
    LaunchedEffect(ready) { if (!ready) clear() }

    fun test(certificate: ByteArray? = null) {
        val verified = session ?: return
        if (work != null || !currentForeground() || target.rdp && certificate == null) return
        val mode = security
        val approved = certificate?.copyOf()
        entered = ""
        showReview = false
        status = 0
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val token = coroutineContext[Job]
            try {
                if (!currentForeground()) return@launch
                if (approved != null) verified.testRdpTransport(approved,mode)
                else verified.testVncTransport(target.port)
                if (work === token && currentForeground()) status =
                    if (target.rdp) R.string.manager_transport_rdp_ok else R.string.manager_transport_vnc_ok
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (changed: RemoteException.Trust) {
                if (work === token && currentForeground()) status =
                    if (target.rdp) R.string.manager_transport_rdp_trust else R.string.manager_transport_vnc_trust
            } catch (_: Exception) {
                if (work === token && currentForeground()) status = R.string.manager_transport_failed
            } finally {
                approved?.fill(0)
                if (work === token) work = null
            }
        }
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
    } else {
        TextButton({
            if (currentForeground()) {
                if (target.rdp) showReview = true else test()
            }
        },enabled = ready && work == null) {
            Text(s(R.string.manager_transport_title))
        }
    }
    if (ready && work != null) Text(s(R.string.manager_transport_working),style = Body,color = Muted)
    if (ready && status != 0) {
        val success = status == R.string.manager_transport_vnc_ok || status == R.string.manager_transport_rdp_ok
        Text(s(status),style = Body,color = if (success) Green else Red)
    }
}
