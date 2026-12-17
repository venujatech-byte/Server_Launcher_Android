package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.RdpSize
import dev.serverlauncher.data.ViewerProtocol
import dev.serverlauncher.data.validRdpAccount
import dev.serverlauncher.data.vncEditorPort
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.RdpSecurity

/** Non-secret defaults for exactly one reviewed viewer launch; no approval to connect or share. */
internal data class ViewerEditorDefaults(
    val security: RdpSecurity = RdpSecurity.NLA,
    val size: RdpSize = RdpSize.Standard,
    val account: String? = null,
)

@Composable
internal fun HostDesktopForm(a: Actions, protocol: ViewerProtocol, address: String, png: FramePicker?) =
    key(a.workspace, a.connection, protocol, address) {
        val owner = a.connection?.host?.config
        val rdp = protocol == ViewerProtocol.RDP
        val sameAccount = owner?.takeIf { it.address == address }?.user?.takeIf(::validRdpAccount)
        var port by remember { mutableStateOf(protocol.defaultPort.toString()) }
        var tls by remember { mutableStateOf(false) }
        var size by remember { mutableStateOf(RdpSize.Standard) }
        var useSsh by remember { mutableStateOf(false) }
        val endpointPort = if (rdp) port else vncEditorPort(port)?.toString().orEmpty()
        val labels = remember { RdpSize.entries.map { "${it.width}×${it.height}" } }

        Spacer(Modifier.height(18.dp))
        SectionHeader(s(if (rdp) R.string.host_rdp_section else R.string.host_vnc_section))
        Rows {
            if (rdp) FieldRow(s(R.string.port),port)
            else FieldRow(s(R.string.host_vnc_port),port,onValue = { value ->
                if (value.length <= 4 && value.all { it in '0'..'9' }) port = value
            })
            FieldRow(s(R.string.host_desktop_transport),s(R.string.host_desktop_tunnel),last = true) {
                Glyph(R.drawable.ic_shield,Green)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(s(if (rdp) R.string.rdp_scope else R.string.vnc_scope),style = Body,color = Muted)
        if (endpointPort.isNotEmpty()) DesktopServices(a,protocol,address,endpointPort)
        if (rdp) {
            SectionHeader(s(R.string.host_desktop_security))
            SegmentedTabs(listOf(s(R.string.rdp_nla_label),s(R.string.rdp_xrdp_label)),if (tls) 1 else 0) { tls = it == 1 }
            Spacer(Modifier.height(8.dp))
            Text(s(if (tls) R.string.rdp_xrdp else R.string.rdp_nla),style = Body,color = if (tls) Orange else Muted)
        }

        SectionHeader(s(R.string.host_desktop_credentials))
        Rows {
            if (rdp && sameAccount != null) {
                ToggleRow(R.drawable.ic_key,s(R.string.host_desktop_same_user),s(R.string.host_desktop_same_help),useSsh) { useSsh = it }
            }
            FieldRow(s(R.string.password),s(R.string.host_desktop_per_session),last = true) {
                Glyph(R.drawable.ic_lock,Dim)
            }
        }
        if (rdp) {
            SectionHeader(s(R.string.rdp_size))
            SegmentedTabs(labels,size.ordinal) { size = RdpSize.entries[it] }
        }
        SectionHeader(s(R.string.host_desktop_sharing))
        Rows {
            FieldRow(s(R.string.host_desktop_input),s(R.string.host_desktop_review))
            FieldRow(s(R.string.host_desktop_manual_clip),s(R.string.host_desktop_review),last = !rdp)
            if (rdp) {
                FieldRow(s(R.string.viewer_audio),s(R.string.host_desktop_review))
                FieldRow(s(R.string.host_desktop_file),s(R.string.host_desktop_readonly),last = true)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(s(R.string.host_desktop_no_save),style = Body,color = Muted)
        val defaults = ViewerEditorDefaults(
            if (tls) RdpSecurity.XRDP_TLS else RdpSecurity.NLA, size, sameAccount.takeIf { useSsh },
        )
        PrivateViewer(a,protocol,address,endpointPort,png,copyOnly = false,defaults = defaults)
        TextButton({ a.go(Page.Desktop) }) { Text(s(R.string.viewer_profiles)) }
        SectionHeader(s(R.string.host_desktop_linux))
        Text(s(if (rdp) R.string.host_desktop_rdp_limits else R.string.host_desktop_vnc_limits),
            style = Body,color = Muted)
    }
