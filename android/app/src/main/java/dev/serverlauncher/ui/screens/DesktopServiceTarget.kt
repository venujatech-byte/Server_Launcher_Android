package dev.serverlauncher.ui.screens

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.ViewerProtocol
import dev.serverlauncher.ui.kit.SectionHeader
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.Body
import dev.serverlauncher.ui.theme.Muted

internal data class DesktopServiceTarget(val protocol: ViewerProtocol, val port: UShort) {
    val rdp get() = protocol == ViewerProtocol.RDP
    val title get() = if (rdp) R.string.manager_xrdp else R.string.manager_tigervnc
    val entry get() = if (rdp) R.string.manager_open_xrdp else R.string.manager_open_tigervnc
    init { require(if (rdp) port.toInt() == 3389 else port.toInt() in 5900..5999) }

    // A restored navigation argument cannot use the previous workspace's selection on another host.
    fun route(workspace: String) = "${protocol.name}:$port:$workspace"

    companion object {
        fun parse(value: String?, workspace: String): DesktopServiceTarget? {
            val parts = value?.takeIf { it.length <= 140 }?.split(':',limit = 3) ?: return null
            if (parts.size != 3 || parts[2] != workspace) return null
            val protocol = when (parts[0]) {
                "RDP" -> ViewerProtocol.RDP
                "VNC" -> ViewerProtocol.VNC
                else -> return null
            }
            val port = privatePort(protocol,"localhost","localhost",parts[1]) ?: return null
            return DesktopServiceTarget(protocol,port)
        }
    }
}

@Composable
internal fun DesktopServiceLinks(a: Actions, vncPort: UShort?) {
    val address = a.connection?.host?.config?.address ?: return
    if (a.preview || a.deviceWorkspace || a.openDesktopTarget == null) return
    SectionHeader(s(R.string.manager_group))
    DesktopServiceLink(a,ViewerProtocol.RDP,address,"3389")
    val port = vncPort?.toInt() ?: 5901
    DesktopServiceLink(a,ViewerProtocol.VNC,address,port.toString())
    Text(if (vncPort == null) s(R.string.manager_vnc_default)
        else s(R.string.manager_vnc_selected,port - 5900,port),style = Body,color = Muted)
}

@Composable
internal fun DesktopServiceLink(a: Actions, protocol: ViewerProtocol, address: String, service: String) {
    val owner = a.connection ?: return
    val config = owner.host.config?.copy() ?: return
    val port = privatePort(protocol,config.address,address,service) ?: return
    if (a.preview || a.deviceWorkspace || owner.host.id != a.workspace || a.openDesktopTarget == null) return
    val latest by rememberUpdatedState(a)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val window = LocalWindowInfo.current
    val pin = owner.host.info?.fingerprint
    val target = DesktopServiceTarget(protocol,port)
    TextButton({
        if (!latest.preview && !latest.covered && window.isWindowFocused &&
            lifecycle.currentState == Lifecycle.State.RESUMED && latest.workspace == owner.host.id &&
            latest.connection === owner && owner.host.config == config && owner.host.info?.fingerprint == pin) {
            latest.openDesktopTarget?.invoke(true,target.route(latest.workspace))
        }
    },enabled = !a.covered) { Text(s(target.entry)) }
}
