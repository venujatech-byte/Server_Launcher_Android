package dev.serverlauncher.ui.screens

import android.os.SystemClock
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource as s
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*

@Composable
internal fun PrivateViewer(a: Actions, protocol: ViewerProtocol, address: String, service: String, png: FramePicker?,
                           copyOnly: Boolean) {
    if (a.preview) return
    SectionHeader(s(R.string.viewer_builtin,protocol.name))
    if (copyOnly) {
        Text(s(R.string.viewer_builtin_manual),style = Body,color = Muted)
        return
    }
    val route = a.connection
    val host = route?.host
    // UniFFI records are mutable; compare against the reviewed snapshot.
    val config = host?.config?.copy()
    if (a.deviceWorkspace || route == null || host == null || config == null || host.id != a.workspace) {
        Text(s(R.string.viewer_builtin_host),style = Body,color = Muted)
        TextButton(a.panel, enabled = !a.covered) { Text(s(R.string.viewer_pick_host)) }
        return
    }
    val session = a.verifiedSession
    val port = privatePort(protocol,config.address,address,service)
    val rdp = protocol == ViewerProtocol.RDP
    val sshPin = host.info?.fingerprint.orEmpty()
    var active by remember(protocol,session,port,address,config,sshPin,a.covered) { mutableStateOf<ViewerRun?>(null) }
    val account = accountEndpoint(config.address,config.port.toInt(),config.user)
    if (port != null && (png != null || session != null)) {
        Text(s(R.string.vnc_path,account,port.toInt()),style = Mono,color = Ink)
        if (png != null) FramePreparation(png)
    }
    val choice = if (rdp && port != null) key(address,port,sshPin) { RdpFilePicker(a) } else null
    when {
        port == null -> Text(s(if (rdp) R.string.rdp_scope else R.string.vnc_scope),style = Body,color = Muted)
        session == null && choice?.busy == true -> Unit // Picker already offers a scoped reconnect.
        session == null && (png?.document != null || png?.cancelLogin != null) -> FrameReconnect(a)
        session == null -> TextButton({ a.go(Page.Overview) }) { Text(s(R.string.vnc_need_ssh)) }
        else -> {
            val owner = rememberCoroutineScope()
            val latest by rememberUpdatedState(a)
            val latestChoice by rememberUpdatedState(choice)
            val selected = choice?.document
            // Compare the exact verified snapshot instead of reparsing the address and pin on every frame.
            val current = { !latest.covered && !latest.preview && latest.workspace == host.id &&
                latest.connection === route && host.config == config && host.info?.fingerprint == sshPin &&
                route.liveSession === session }
            BottomActions(s(R.string.viewer_builtin_open,protocol.name),{
                if (active == null && current() && latestChoice?.busy != true &&
                    latestChoice?.document === selected &&
                    (selected == null || selected.available(session,SystemClock.elapsedRealtime()))) {
                    active = ViewerRun(owner,session,port,png?.take?.invoke(),selected,current)
                }
            },icon = R.drawable.ic_monitor,enabled = !a.covered && png?.loading != true && choice?.busy != true)
            active?.let { run ->
                val record: (ActivityResultCode) -> Unit = { ActivityLog.record(a.workspace,ActivityKind.Desktop,it) }
                val dismiss = { if (active === run) active = null }
                if (rdp) RdpPanel(run,account,record,sshPin,dismiss)
                else VncPanel(run,account,sshPin,record,dismiss)
            }
        }
    }
}

@Composable
internal fun ViewerInput(enabled: Boolean, change: (Boolean) -> Unit) {
    ToggleRow(R.drawable.ic_monitor,s(R.string.vnc_control),s(R.string.vnc_control_hint),enabled,change)
}
