package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.DesktopBook
import dev.serverlauncher.data.RdpCustomSize
import dev.serverlauncher.data.HostViewerSettings
import dev.serverlauncher.data.RdpSize
import dev.serverlauncher.data.viewerHostBinding
import dev.serverlauncher.data.ViewerProtocol
import dev.serverlauncher.data.validRdpAccount
import dev.serverlauncher.data.vncEditorPort
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.RdpSecurity
import uniffi.server_launcher_core.readNotebook
import uniffi.server_launcher_core.saveNotebook

/** Non-secret defaults for exactly one reviewed viewer launch; no approval to connect or share. */
internal data class ViewerEditorDefaults(
    val security: RdpSecurity = RdpSecurity.NLA,
    val size: RdpSize = RdpSize.Standard,
    val account: String? = null,
    val customSize: RdpCustomSize? = null,
)

private data class ViewerFormDraft(
    val port: String, val tls: Boolean, val preset: RdpSize, val custom: Boolean,
    val width: String, val height: String, val useSsh: Boolean,
)

// The production book still uses the same native notebook CAS. A synthetic entry fixture can
// supply storage without touching device credentials or bypassing any of the host gates.
internal val LocalHostDesktopBook = staticCompositionLocalOf<(String) -> DesktopBook> {
    { workspace -> DesktopBook(workspace,::readNotebook,::saveNotebook) }
}

internal fun desktopBinding(host: Host?, active: String, address: String): String? {
    val config = host?.config ?: return null
    if (host.id != active || config.address != address) return null
    return viewerHostBinding(host.id,address,config.port.toInt(),config.user,host.info?.fingerprint,config.strict)
}

internal fun HostViewerSettings?.initialReview(account: String?) = ViewerEditorDefaults(
    if (this?.xrdpTls == true) RdpSecurity.XRDP_TLS else RdpSecurity.NLA,
    this?.rdpSize ?: RdpSize.Standard,
    account?.takeIf { this?.useSshAccount == true && validRdpAccount(it) },
    this?.customRdpSize,
)

@Composable
internal fun HostDesktopForm(a: Actions, protocol: ViewerProtocol, address: String, savedTarget: Boolean) {
    val stillSaved by rememberUpdatedState(savedTarget)
    val latest by rememberUpdatedState(a)
    val binding = if (savedTarget) desktopBinding(a.connection?.host,a.workspace,address) else null
    key(a.workspace, a.connection, protocol, address, savedTarget, binding) {
        val owner = a.connection?.host?.config?.takeIf { savedTarget }
        val editable = savedTarget || a.preview
        val protected = owner?.unlock == true
        val makeBook = LocalHostDesktopBook.current
        val book = remember(a.workspace,makeBook) { makeBook(a.workspace) }
        val scope = rememberCoroutineScope()
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val stage by lifecycle.currentStateFlow.collectAsState()
        var snapshot by remember { mutableStateOf<DesktopBook.Snapshot?>(null) }
        var job by remember { mutableStateOf<Job?>(null) }
        var problem by remember { mutableStateOf(false) }
        val rdp = protocol == ViewerProtocol.RDP
        val sameAccount = owner?.takeIf { it.address == address }?.user?.takeIf(::validRdpAccount)
        var port by remember { mutableStateOf(protocol.defaultPort.toString()) }
        var tls by remember { mutableStateOf(false) }
        val size = remember { RdpSizeDraft(RdpSize.Standard) }
        var useSsh by remember { mutableStateOf(false) }
        val entered = port
        val parsedVnc = if (rdp) null else vncEditorPort(entered)
        val displayPort = parsedVnc?.takeIf { entered.length <= 2 }
        // A display number is a draft, not a port approved for saving or connecting.
        val endpointPort = if (rdp) entered else parsedVnc?.takeIf { entered.length == 4 }?.toString().orEmpty()
        val proposed = binding?.let {
            endpointPort.toIntOrNull()?.takeIf { !rdp || size.valid }?.let { n ->
                HostViewerSettings(protocol,it,n,tls,size.preset,useSsh && sameAccount != null)
                    .withCustomRdpSize(size.requested)
            }
        }
        fun current(): Boolean = stillSaved && !latest.preview && !latest.covered && binding != null &&
            lifecycle.currentState == Lifecycle.State.RESUMED &&
            desktopBinding(latest.connection?.host,latest.workspace,address) == binding
        fun rawDraft() = ViewerFormDraft(port,tls,size.preset,size.custom,size.width,size.height,useSsh)
        fun change(write: HostViewerSettings? = null) {
            if (!current() || job?.isActive == true || write != null && snapshot == null) return
            val previous = snapshot
            val beforeLoad = if (write == null) rawDraft() else null
            job = scope.launch {
                problem = false
                try {
                    val result = withContext(Dispatchers.IO) {
                        if (write == null) book.load() else book.saveSettings(requireNotNull(previous),write)
                    }
                    if (!current()) return@launch
                    snapshot = result
                    // Keep the fetched save baseline without replacing edits made during the load.
                    if (beforeLoad != null && beforeLoad == rawDraft()) result.profiles.settings(protocol,binding)?.let {
                        port = it.port.toString()
                        tls = it.xrdpTls
                        size.load(it.rdpSize,it.customRdpSize)
                        useSsh = it.useSshAccount
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { if (current()) { snapshot = null; problem = true } }
                finally { job = null }
            }
        }
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
            if (protected) {
                job?.cancel()
                snapshot = null
                port = protocol.defaultPort.toString()
                tls = false
                size.load(RdpSize.Standard)
                useSsh = false
            }
        }

        Spacer(Modifier.height(18.dp))
        if (savedTarget && a.openDesktopTarget != null) Card {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),verticalAlignment = Alignment.CenterVertically) {
                Badge(R.drawable.ic_monitor,Tone.Info)
                if (endpointPort.isNotEmpty()) DesktopServiceLink(a,protocol,address,endpointPort)
                else Text(s(R.string.manager_open_tigervnc),Modifier.padding(horizontal = 12.dp,vertical = 8.dp),
                    style = Label,color = Muted)
            }
        }
        SectionHeader(s(if (rdp) R.string.host_rdp_section else R.string.host_vnc_section))
        if (!editable) Text(s(R.string.host_desktop_save_host_first),style = Body,color = Muted)
        Rows {
            if (rdp || !editable) FieldRow(s(if (rdp) R.string.port else R.string.host_vnc_port),port)
            else FieldRow(s(R.string.host_vnc_port),port,onValue = { value ->
                if (value.length <= 4 && value.all { it in '0'..'9' }) port = value
            })
            FieldRow(s(R.string.host_desktop_transport),s(R.string.host_desktop_tunnel),last = !rdp) {
                Glyph(R.drawable.ic_shield,Green)
            }
            if (rdp) Column(Modifier.padding(horizontal = 16.dp,vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s(R.string.host_desktop_security),style = Label,color = Ink)
                SegmentedTabs(listOf(s(R.string.rdp_nla_label),s(R.string.rdp_xrdp_label)),if (tls) 1 else 0,
                    if (editable) { choice -> tls = choice == 1 } else null)
                Text(s(if (tls) R.string.rdp_xrdp else R.string.rdp_nla),style = Body,color = if (tls) Orange else Muted)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(s(if (rdp) R.string.rdp_scope else R.string.vnc_scope),style = Body,color = Muted)
        if (editable && !rdp && endpointPort.isEmpty()) {
            if (displayPort != null && (binding != null || a.preview)) {
                TextButton({
                    if (port == entered && (latest.preview || current())) port = displayPort.toString()
                },enabled = a.preview || stage == Lifecycle.State.RESUMED && current()) {
                    Text(s(R.string.viewer_use_vnc_display,displayPort,entered))
                }
            } else Text(s(if (displayPort == null) R.string.host_vnc_port_hint else R.string.host_desktop_save_host_first),
                style = Body,color = if (entered.isEmpty()) Muted else Orange)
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
            RdpSizeFields(size,allowCustom = editable,editable = editable)
            Text(s(R.string.rdp_custom_size_editor_hint),style = Body,color = Muted)
        }
        SectionHeader(s(R.string.host_desktop_sharing))
        Rows {
            FieldRow(s(R.string.host_desktop_input),s(R.string.host_desktop_review))
            FieldRow(s(R.string.host_desktop_manual_clip),s(R.string.host_desktop_review),last = !rdp)
            if (rdp) FieldRow(s(R.string.viewer_audio),s(R.string.host_desktop_review),last = true)
        }
        if (rdp) {
            SectionHeader(s(R.string.host_desktop_devices))
            Rows { FieldRow(s(R.string.host_desktop_file),s(R.string.host_desktop_readonly),last = true) }
        }
        Spacer(Modifier.height(8.dp))
        Text(s(R.string.host_desktop_no_save),style = Body,color = Muted)
        if (binding != null && !a.preview) {
            val ready = stage == Lifecycle.State.RESUMED && current() && job?.isActive != true
            if (problem) Text(s(R.string.viewer_storage_error),style = Body,color = Red)
            if (snapshot == null) TextButton({
                if (protected) a.unlock { change() } else change()
            }, enabled = ready) {
                Text(s(if (protected) R.string.viewer_unlock else R.string.host_desktop_load))
            }
            else if (rdp || proposed != null) BottomActions(s(R.string.host_desktop_save), {
                proposed?.let { write -> if (protected) a.unlock { change(write) } else change(write) }
            },icon = R.drawable.ic_check,
                enabled = ready && proposed != null && snapshot?.profiles?.settings(protocol,binding) != proposed)
        }
        if (editable) {
            if (endpointPort.isNotEmpty()) DesktopServices(a,protocol,address,endpointPort)
            val defaults = ViewerEditorDefaults(
                if (tls) RdpSecurity.XRDP_TLS else RdpSecurity.NLA,size.preset,sameAccount.takeIf { useSsh },
                size.requested,
            )
            if (endpointPort.isNotEmpty() && (!rdp || size.valid))
                PrivateViewer(a,protocol,address,endpointPort,rememberFramePicker(a),copyOnly = false,defaults = defaults)
            TextButton({ a.go(Page.Desktop) }) { Text(s(R.string.viewer_profiles)) }
        }
        SectionHeader(s(R.string.host_desktop_linux))
        Text(s(if (rdp) R.string.host_desktop_rdp_limits else R.string.host_desktop_vnc_limits),
            style = Body,color = Muted)
    }
}
