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
internal fun PrivateViewer(a: Actions, protocol: ViewerProtocol, address: String, service: String) {
    if (a.preview || a.deviceWorkspace) return
    val host = a.connection?.host ?: return
    val config = host.config ?: return
    if (host.id != a.workspace) return
    val session = a.verifiedSession
    val port = privatePort(protocol,config.address,address,service)
    val rdp = protocol == ViewerProtocol.RDP
    var open by remember(protocol,session,port,address,a.covered) { mutableStateOf(false) }
    SectionHeader(s(if (rdp) R.string.rdp_private else R.string.vnc_private))
    when {
        port == null -> Text(s(if (rdp) R.string.rdp_scope else R.string.vnc_scope),style = Body,color = Muted)
        session == null -> TextButton({ a.go(Page.Overview) }) { Text(s(R.string.vnc_need_ssh)) }
        else -> {
            val account = accountEndpoint(config.address,config.port.toInt(),config.user)
            Text(s(R.string.vnc_path,account,port.toInt()),style = Mono,color = Ink)
            TextButton({ if (!a.covered && a.verifiedSession === session) open = true }) { Text(s(R.string.vnc_review)) }
            if (open) {
                val owner = rememberCoroutineScope()
                val latest by rememberUpdatedState(a)
                val run = remember(session,port) {
                    ViewerRun(owner,session,port) { !latest.covered && latest.verifiedSession === session }
                }
                val record: (ActivityResultCode) -> Unit = { ActivityLog.record(a.workspace,ActivityKind.Desktop,it) }
                if (rdp) RdpPanel(run,account,record) { open = false }
                else VncPanel(run,account,host.info?.fingerprint.orEmpty(),record) { open = false }
            }
        }
    }
    SectionHeader(s(R.string.vnc_external))
}

@Composable
internal fun ViewerInput(enabled: Boolean, change: (Boolean) -> Unit) {
    ToggleRow(R.drawable.ic_monitor,s(R.string.vnc_control),s(R.string.vnc_control_hint),enabled,change)
}
