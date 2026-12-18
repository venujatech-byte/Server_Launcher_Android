package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.readNotebook
import uniffi.server_launcher_core.saveNotebook

@Composable
internal fun Desktop(a: Actions, name: String, request: DesktopServiceTarget? = null) =
    DesktopBody(a,name,rememberFramePicker(a),request)

@Composable
private fun DesktopBody(a: Actions, name: String, png: FramePicker?,
                        request: DesktopServiceTarget?) = key(a.workspace,a.connection,request) {
    val book = remember { DesktopBook(a.workspace,::readNotebook,::saveNotebook) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val protected = a.connection?.host?.config?.unlock == true
    var snapshot by remember { mutableStateOf<DesktopBook.Snapshot?>(null) }
    var selection by remember { mutableStateOf<DesktopProfile?>(null) }
    var protocol by remember { mutableStateOf(request?.protocol ?: ViewerProtocol.RDP) }
    var expanded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun change(write: Boolean, desired: DesktopProfile? = null) {
        if (busy || a.preview || !scope.isActive) return
        val original = snapshot
        val previous = selection
        job = scope.launch {
            busy = true
            error = false
            try {
                snapshot = withContext(Dispatchers.IO) {
                    if (write) book.commit(requireNotNull(original),previous,desired) else book.load()
                }
                selection = desired
                if (write) ActivityLog.record(a.workspace,ActivityKind.Desktop)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                snapshot = null
                selection = null
                error = true
            } finally { busy = false }
        }
    }
    LaunchedEffect(book) { if (!protected) change(false) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (protected && event == Lifecycle.Event.ON_STOP) {
                job?.cancel()
                snapshot = null
                selection = null
                expanded = false
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    ScreenScaffold(s(R.string.remote_viewer), name, a.back) {
        val saved = snapshot?.profiles?.items.orEmpty()
        if (busy) Text(s(R.string.viewer_loading),style = Body,color = Muted)
        if (error) Text(s(R.string.viewer_storage_error),style = Body,color = Red)
        if (snapshot == null && !busy && !a.preview) {
            TextButton({
                if (protected) a.unlock { change(false) } else change(false)
            }) { Text(s(if (protected) R.string.viewer_unlock else R.string.retry)) }
        }
        if (saved.isNotEmpty()) {
            SectionHeader(s(R.string.viewer_profiles),s(R.string.viewer_new)) {
                if (!busy) { selection = null; expanded = false }
            }
            Rows {
                ListRow(R.drawable.ic_monitor,selection?.nickname ?: s(R.string.viewer_list),
                    s(R.string.viewer_count,saved.size),onClick = { if (!busy) expanded = true }) {
                    Glyph(R.drawable.ic_chevron_down,Blue)
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        SegmentedTabs(listOf(s(R.string.rdp),s(R.string.vnc)), protocol.ordinal) {
            if (!busy && protocol.ordinal != it) {
                selection = null
                protocol = ViewerProtocol.entries[it]
            }
        }
        val endpoint = a.connection?.host?.config?.address.orEmpty()
        val binding = desktopBinding(a.connection?.host,a.workspace,endpoint)
        val profiles = snapshot?.profiles
        val settings = profiles?.settings(protocol,binding)
        DesktopForm(a, protocol, endpoint, selection,
            if (snapshot == null) null else { item -> change(true,item) },png,settings,
            request?.takeIf { it.protocol == protocol }?.port?.toInt(),
            profiles?.settings(ViewerProtocol.VNC,binding)?.port?.toUShort())
        if (expanded) AlertDialog(onDismissRequest = { expanded = false },properties = viewerDialog,
            title = { Text(s(R.string.viewer_profiles)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (item in saved) ListRow(R.drawable.ic_monitor,item.nickname,
                        item.protocol.name + " · " + endpointLabel(item.address,item.port),onClick = {
                            selection = item
                            protocol = item.protocol
                            expanded = false
                        })
                }
            },
            containerColor = SurfaceColor,
            confirmButton = { TextButton({ expanded = false }) { Text(s(R.string.back)) } })
    }
}

@Composable
internal fun DesktopForm(
    a: Actions, protocol: ViewerProtocol, initialAddress: String, profile: DesktopProfile? = null,
    save: ((DesktopProfile?) -> Unit)? = null, png: FramePicker? = null,
    hostSettings: HostViewerSettings? = null, requestedPort: Int? = null, savedVncPort: UShort? = null,
) = key(a.workspace, protocol, initialAddress, profile, requestedPort) {
    var nickname by remember { mutableStateOf(profile?.nickname.orEmpty()) }
    var address by remember { mutableStateOf(profile?.address ?: initialAddress) }
    var port by remember { mutableStateOf((profile?.port ?: requestedPort ?: hostSettings?.port ?: protocol.defaultPort).toString()) }
    var portEdited by remember { mutableStateOf(false) }
    LaunchedEffect(hostSettings) {
        if (profile == null && requestedPort == null && !portEdited && hostSettings != null) port = hostSettings.port.toString()
    }
    var copyOnly by remember { mutableStateOf(profile?.copyOnly == true) }
    var audio by remember { mutableIntStateOf(profile?.audio ?: 2) }
    var lowBandwidth by remember { mutableStateOf(profile?.lowBandwidth == true) }
    var error by remember { mutableIntStateOf(0) }
    var remove by remember { mutableStateOf(false) }
    val route = remember(address,port,audio,lowBandwidth) { ViewerRoute.from(protocol,address,port,audio,lowBandwidth) }
    SectionHeader(s(if (profile == null) R.string.viewer_endpoint else R.string.viewer_edit))
    Rows {
        if (save != null) FieldRow(s(R.string.viewer_nickname),nickname,onValue = { nickname = it; error = 0 })
        FieldRow(s(R.string.hostname),address,onValue = { address = it; error = 0 })
        FieldRow(s(R.string.port),port,last = true,onValue = { port = it; portEdited = true; error = 0 })
    }
    val owner = a.connection
    val latest by rememberUpdatedState(a)
    fun displayPort(current: Actions, value: String): Int? {
        val host = owner?.host ?: return null
        val config = host.config ?: return null
        if (protocol != ViewerProtocol.VNC || !portEdited || copyOnly || value.length !in 1..2 ||
            current.preview || current.covered || current.deviceWorkspace ||
            current.connection !== owner || current.workspace != host.id || config.id != host.id ||
            !hasVerifiedRoute(config.strict,config.address,host.info?.fingerprint)) return null
        val canonical = vncEditorPort(value) ?: return null
        return canonical.takeIf { privatePort(protocol,config.address,address,it.toString()) != null }
    }
    val entered = port
    val endpoint = address
    displayPort(a,entered)?.let { canonical ->
        TextButton({
            if (port == entered && address == endpoint && displayPort(latest,entered) == canonical) {
                port = canonical.toString()
                error = 0
            }
        }) { Text(s(R.string.viewer_use_vnc_display,canonical,entered)) }
    }
    Spacer(Modifier.height(10.dp))
    val privateSettings = hostSettings.takeIf { profile == null && address == initialAddress }
    PrivateViewer(a,protocol,address,port,png,copyOnly,privateSettings.initialReview(a.connection?.host?.config?.user))
    val selectedVncPort = if (protocol == ViewerProtocol.VNC && !copyOnly &&
        (profile != null || requestedPort != null || portEdited))
        privatePort(protocol,owner?.host?.config?.address.orEmpty(),address,port) else null
    DesktopServiceLinks(a,selectedVncPort ?: savedVncPort)
    DesktopServices(a,protocol,address,port)
    Spacer(Modifier.height(12.dp))
    SectionHeader(s(R.string.viewer_external))
    Rows {
        if (protocol == ViewerProtocol.RDP) {
            val modes = listOf(R.string.viewer_audio_phone,R.string.viewer_audio_host,R.string.viewer_audio_off)
            FieldRow(s(R.string.viewer_audio),s(modes[audio]),onClick = { audio = (audio + 1) % modes.size }) {
                Glyph(R.drawable.ic_chevron_down,Blue)
            }
            ToggleRow(R.drawable.ic_activity,s(R.string.viewer_low),s(R.string.viewer_low_hint),lowBandwidth) { lowBandwidth = it }
        }
        ToggleRow(R.drawable.ic_copy,s(R.string.viewer_manual),s(R.string.viewer_manual_hint),copyOnly) { copyOnly = it }
    }
    if (save != null) Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton({
            val label = nickname.trim()
            when {
                route == null -> error = R.string.viewer_invalid
                label.length !in 1..48 || !validFileName(label) -> error = R.string.viewer_bad_name
                else -> save(DesktopProfile(label,protocol,address,port.toInt(),copyOnly,audio,lowBandwidth))
            }
        }) { Text(s(R.string.viewer_save)) }
        if (profile != null) TextButton({ remove = true }) { Text(s(R.string.viewer_remove),color = Red) }
    }
    if (remove && profile != null && save != null) AlertDialog(onDismissRequest = { remove = false },
        properties = viewerDialog, title = { Text(s(R.string.viewer_remove)) },
        text = { Text(s(R.string.viewer_remove_message,profile.nickname)) },
        dismissButton = { TextButton({ remove = false }) { Text(s(R.string.cancel_run)) } },
        confirmButton = { TextButton({ remove = false; save(null) }) { Text(s(R.string.viewer_remove),color = Red) } })
    if (error != 0) Text(s(error),style = Body,color = Red)
    ViewerHandoff(a,protocol,address,route,copyOnly)
}
