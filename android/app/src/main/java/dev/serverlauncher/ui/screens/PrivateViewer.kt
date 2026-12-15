package dev.serverlauncher.ui.screens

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
internal fun PrivateViewer(a: Actions, protocol: ViewerProtocol, address: String, service: String, png: FramePicker?) {
    if (a.preview || a.deviceWorkspace) return
    val host = a.connection?.host ?: return
    val config = host.config ?: return
    if (host.id != a.workspace) return
    val session = a.verifiedSession
    val port = privatePort(protocol,config.address,address,service)
    val rdp = protocol == ViewerProtocol.RDP
    var active by remember(protocol,session,port,address,a.covered) { mutableStateOf<ViewerRun?>(null) }
    SectionHeader(s(if (rdp) R.string.rdp_private else R.string.vnc_private))
    val account = accountEndpoint(config.address,config.port.toInt(),config.user)
    if (port != null && (png != null || session != null)) {
        Text(s(R.string.vnc_path,account,port.toInt()),style = Mono,color = Ink)
        if (png != null) FramePreparation(png)
    }
    when {
        port == null -> Text(s(if (rdp) R.string.rdp_scope else R.string.vnc_scope),style = Body,color = Muted)
        session == null && png?.document != null -> FrameReconnect(a)
        session == null -> TextButton({ a.go(Page.Overview) }) { Text(s(R.string.vnc_need_ssh)) }
        else -> {
            val owner = rememberCoroutineScope()
            val latest by rememberUpdatedState(a)
            val current = { !latest.covered && latest.verifiedSession === session }
            TextButton({
                if (active == null && current()) active = ViewerRun(owner,session,port,png?.take?.invoke(),current)
            },enabled = png?.loading != true) { Text(s(R.string.vnc_review)) }
            active?.let { run ->
                val record: (ActivityResultCode) -> Unit = { ActivityLog.record(a.workspace,ActivityKind.Desktop,it) }
                if (rdp) RdpPanel(run,account,record) { active = null }
                else VncPanel(run,account,host.info?.fingerprint.orEmpty(),record) { active = null }
            }
        }
    }
    SectionHeader(s(R.string.vnc_external))
}

@Composable
internal fun ViewerInput(enabled: Boolean, change: (Boolean) -> Unit) {
    ToggleRow(R.drawable.ic_monitor,s(R.string.vnc_control),s(R.string.vnc_control_hint),enabled,change)
}
