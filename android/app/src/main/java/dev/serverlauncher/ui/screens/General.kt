package dev.serverlauncher.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import uniffi.server_launcher_core.RemoteException
import dev.serverlauncher.data.messageId
import dev.serverlauncher.data.hasVerifiedRoute
import dev.serverlauncher.data.validRemoteAddress
import dev.serverlauncher.data.ViewerProtocol
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.HostConfig
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

@Composable
fun General(a: Actions, host: Host?, startSsh: Boolean, check: Check = rememberCheck(host?.id)) {
    val info = host?.info
    var tab by rememberSaveable(host?.id) { mutableIntStateOf(if (startSsh) 1 else 0) }
    var config by remember(host?.id) { mutableStateOf(host?.config ?: HostConfig(
        "",host?.name.orEmpty(),info?.address.orEmpty(),info?.port?.toUShort() ?: 22u,
        info?.user.orEmpty(),info?.directory.orEmpty(),true,host != null,30u,false)) }
    // Tailscale is a one-time path, never a stored identity or an automatic login.
    var method by remember(host?.id) { mutableStateOf(if (config.passwordAuth) SshLogin.Password else SshLogin.Key) }
    val tailscale = method == SshLogin.Tailscale
    val adding = host == null && !a.preview
    val focus = LocalFocusManager.current
    var deleting by remember { mutableStateOf(false) }
    if (deleting && host != null) androidx.compose.material3.AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text(s(R.string.remove_host)) }, text = { Text(s(R.string.confirm_delete,host.name)) },
        confirmButton = { androidx.compose.material3.TextButton({ deleting = false; a.delete(host.id) }) {
            Text(s(R.string.remove_host),color = Red)
        } },
        dismissButton = { androidx.compose.material3.TextButton({ deleting = false }) { Text(s(R.string.cancel_run)) } }
    )
    val pending = { a.go(Page.Placeholder) }
    var name by remember { mutableStateOf(host?.name.orEmpty()) }
    var address by remember { mutableStateOf(info?.address.orEmpty()) }
    var port by remember { mutableStateOf(info?.port?.toString() ?: "22") }
    var user by remember { mutableStateOf(info?.user.orEmpty()) }
    var directory by remember { mutableStateOf(info?.directory.orEmpty()) }
    val number = port.toIntOrNull()
    val wrongPort = tailscale && number != 22
    val valid = name.isNotBlank() && validRemoteAddress(address) && !wrongPort &&
        number in 1..65535 && user.isNotBlank() && user.none(Char::isWhitespace) && directory.none(Char::isISOControl)
    if (check.review != null) return check.Result(a)
    fun draft() = config.copy(name = name.trim(), address = address, port = port.toUShort(), user = user,
        directory = directory, strict = true, passwordAuth = method == SshLogin.Password)
    val hasCredential = host?.identity?.let { it.hasPassword || it.publicKey != null } == true
    val targetChanged = config.address != address || config.port != port.toUShortOrNull() || config.user != user
    val moved = hasCredential && targetChanged
    val verifyFirst = tailscale || method == SshLogin.Password && !a.preview &&
        (targetChanged || !hasVerifiedRoute(config.strict, address, info?.fingerprint))
    var tried by remember { mutableStateOf(false) }
    val session = a.verifiedSession
    val scope = rememberCoroutineScope()
    var browse by remember { mutableStateOf(false) }
    if (browse) {
        var paths by remember { mutableStateOf<List<String>?>(null) }
        var failure by remember { mutableIntStateOf(0) }
        LaunchedEffect(session) {
            if (session == null || moved || host == null) failure = R.string.connect_first
            else try { paths = session.folders() } catch (e: RemoteException) { failure = e.messageId() }
        }
        AlertDialog(onDismissRequest = { browse = false },containerColor = SurfaceColor,
            title = { Text(s(R.string.start_directory),color = Ink) },
            text = {
                if (paths == null) Text(s(if (failure != 0) failure else R.string.connecting),color = Muted)
                else LazyColumn { items(paths.orEmpty()) { path ->
                    TextButton({ directory = path; browse = false }) { Text(path,color = Blue) }
                } }
            },
            confirmButton = { TextButton({ browse = false }) { Text(s(R.string.cancel_run)) } })
    }
    fun submit(verify: Boolean) {
        focus.clearFocus()
        when {
            !valid -> tried = true
            verify && a.preview -> if (info != null) a.go(Page.Trust) else pending()
            verify || tailscale || moved || !config.strict -> check.test(draft())
            else -> a.save(draft())
        }
    }
    ScreenScaffold(s(if (host == null) R.string.add_host else R.string.edit_remote),
        host?.let { s(R.string.workspace_ssh,it.name) } ?: s(R.string.ssh),a.back,
        trailing = { if (tab < 2 && host?.config != null) IconButton({ deleting = true }) {
            Glyph(R.drawable.ic_ellipsis, description = s(R.string.remove_host))
        } },
        actions = { if (tab < 2) {
            val idle = check.message != R.string.testing
            // Keep errors visible when the keyboard leaves only the last field in view.
            when {
                wrongPort -> Text(s(R.string.tail_port),style = Body,color = Red)
                tried && !valid -> Text(s(R.string.invalid),style = Body,color = Red)
                else -> check.Message()
            }
            if (verifyFirst) BottomActions(s(R.string.verify_host), { submit(true) },
                if (!tailscale && !moved && config.strict) s(R.string.save_host) else null, { submit(false) },
                icon = R.drawable.ic_shield, enabled = idle && !wrongPort, secondaryEnabled = idle)
            else BottomActions(s(R.string.save_host), { submit(false) }, s(R.string.check_key), { submit(true) },
                icon = R.drawable.ic_check, secondaryIcon = R.drawable.ic_activity, enabled = idle, secondaryEnabled = idle)
        } }) {
        SegmentedTabs(listOf(s(R.string.general),s(R.string.ssh),s(R.string.rdp),s(R.string.vnc)),tab) { tab = it }
        if (tab >= 2) {
            val owner = a.connection?.host
            val savedTarget = !a.preview && !targetChanged && host?.let { saved ->
                val original = saved.config
                saved.id == a.workspace && owner != null && original != null && original == owner.config &&
                    original.unlock == config.unlock && info?.fingerprint == owner.info?.fingerprint
            } == true
            HostDesktopForm(a, if (tab == 2) ViewerProtocol.RDP else ViewerProtocol.VNC, address, savedTarget)
            return@ScreenScaffold
        }
        Spacer(Modifier.height(18.dp))
        if (moved) Text(s(R.string.recheck_identity),style = Body,color = Muted)
        else if (!config.strict) Text(s(R.string.trust_needed),style = Body,color = Muted)
        if (tab == 1) {
            SshMethod(method, adding, number) { method = it }
            if (adding && tailscale) {
                val context = LocalContext.current
                val lifecycle = LocalLifecycleOwner.current.lifecycle
                if (a.preferences.requiresLock) Text(s(R.string.tail_add_lock), style = Body, color = Orange)
                TextButton({
                    if (!a.covered && method == SshLogin.Tailscale && lifecycle.currentState == Lifecycle.State.RESUMED) {
                        focus.clearFocus()
                        openTailscaleApp(context)
                    }
                }, enabled = !a.covered) { Text(s(R.string.tail_app)) }
            }
            Spacer(Modifier.height(14.dp))
            Ssh(a,host.takeUnless { targetChanged },config,method) { config = it }
        } else {
            Spacer(Modifier.height(14.dp))
            Card {
                Spacer(Modifier.height(1.dp))
                FieldRow(s(R.string.display_name),name,onValue = { name = it })
                FieldRow(s(R.string.hostname),address,onValue = { address = it })
                FieldRow(s(R.string.port),port,onValue = { port = it })
                FieldRow(s(R.string.user),user,onValue = { user = it })
                FieldRow(s(R.string.start_directory),directory,last = true,onValue = { directory = it }) {
                    IconButton({ if (a.preview) pending() else browse = true }) { Glyph(R.drawable.ic_folder,Blue,description = s(R.string.start_directory)) }
                }
                Spacer(Modifier.height(10.dp))
            }
            if (host != null && (a.preview || session != null && !moved)) {
                Spacer(Modifier.height(18.dp))
                Rows { ListRow(R.drawable.ic_server,if (a.preview) host.os else a.connection?.stats?.os ?: "–",
                    if (a.preview) info?.lastVerified.orEmpty() else host.detail,Tone.Good,{
                        if (a.preview) pending() else scope.launch { a.connection?.load(true) }
                    }) {
                    Glyph(R.drawable.ic_refresh_cw,Green)
                } }
            }
        }
    }
}
