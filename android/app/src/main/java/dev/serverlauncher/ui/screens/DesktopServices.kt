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
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*

@Composable
internal fun DesktopServices(a: Actions, protocol: ViewerProtocol, address: String, service: String) {
    var open by remember { mutableStateOf(false) }
    TextButton({ open = true }) { Text(s(R.string.viewer_host_review)) }
    if (!open) return
    val connection = a.connection
    val config = connection?.host?.config
    val pin = connection?.host?.info?.fingerprint
    val close = { open = false }
    fun go(page: Page) { close(); a.go(page) }
    AlertDialog(onDismissRequest = close,properties = viewerDialog,containerColor = SurfaceColor,
        title = { Text(s(R.string.viewer_host_review)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(s(R.string.viewer_checklist,protocol.name),style = Label,color = Ink)
                Text(s(R.string.viewer_check_host),style = Body,color = Muted)
                Text(s(if (protocol == ViewerProtocol.RDP) R.string.viewer_check_rdp else R.string.viewer_check_vnc),
                    style = Body,color = Muted)
                Text(s(R.string.viewer_check_client),style = Body,color = Muted)
                if (!a.preview && config != null) {
                    SectionHeader(s(R.string.viewer_ssh_status))
                    when {
                        config.address != address && address != "127.0.0.1" ->
                            Text(s(R.string.viewer_mismatch),style = Body,color = Orange)
                        !hasVerifiedRoute(config.strict,config.address,pin) ->
                            TextButton({ go(Page.Overview) }) { Text(s(R.string.verify_host)) }
                        else -> {
                            Text(accountEndpoint(config.address,config.port.toInt(),config.user),style = Mono,color = Ink)
                            Text(s(R.string.saved_fingerprint) + "\n" + pin,style = Mono,color = Muted)
                            val session = a.verifiedSession
                            if (session == null) TextButton({ go(Page.Overview) }) { Text(s(R.string.connect_first)) }
                            else key(session) {
                                connection.stats?.os?.takeIf { os -> os.none { it.category == CharCategory.FORMAT } }?.let {
                                    Text(s(R.string.ssh_os,it),style = Body,color = Ink)
                                }
                                privatePort(protocol,config.address,address,service)?.let { port ->
                                    ListenerCheck(a,port)
                                    DesktopXfceCheck(a,protocol,address,port) { open }
                                }
                                UnitSnapshot(a,protocol)
                                TextButton({ go(Page.Listeners) }) { Text(s(R.string.viewer_listeners)) }
                            }
                        }
                    }
                    TextButton({ go(Page.Logs) }) { Text(s(R.string.viewer_activity)) }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(s(R.string.back)) } })
}

@Composable
private fun UnitSnapshot(a: Actions, protocol: ViewerProtocol) {
    var account by remember { mutableStateOf<Boolean?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    Text(s(R.string.viewer_status_hint),style = Body,color = Muted)
    Row {
        TextButton({ account = false; refresh++ },Modifier.weight(1f)) { Text(s(R.string.viewer_system_units)) }
        TextButton({ account = true; refresh++ },Modifier.weight(1f)) { Text(s(R.string.viewer_user_units)) }
    }
    val user = account ?: return
    Text(s(if (user) R.string.viewer_user_units else R.string.viewer_system_units),style = Label,color = Ink)
    val result = remoteRead(a,protocol to user,refresh) { session ->
        session.units(user).asSequence().filter { desktopUnit(it.name,protocol) }.take(17).map { it.name to it.active }.toList()
    }
    val rows = result.value
    when {
        result.error != 0 -> Text(s(result.error),style = Body,color = Red)
        rows == null -> Text(s(R.string.viewer_reading),style = Body,color = Muted)
        rows.isEmpty() -> Text(s(R.string.viewer_no_units),style = Body,color = Muted)
        else -> {
            for ((name,status) in rows.take(16)) {
                val label = when (status) {
                    "active" -> R.string.viewer_active
                    "inactive" -> R.string.viewer_inactive
                    "failed" -> R.string.viewer_failed
                    else -> R.string.viewer_other
                }
                Text(name + " · " + s(label),style = Mono,color = if (status == "failed") Red else Ink)
            }
            if (rows.size > 16) Text(s(R.string.viewer_more),style = Body,color = Muted)
        }
    }
}
