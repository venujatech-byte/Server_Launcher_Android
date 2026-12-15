package dev.serverlauncher.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import uniffi.server_launcher_core.HostConfig
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

@Composable
fun General(a: Actions, host: Host?, startSsh: Boolean) {
    val info = host?.info
    var ssh by remember { mutableStateOf(startSsh) }
    var config by remember(host?.id) { mutableStateOf(host?.config ?: HostConfig(
        "",host?.name.orEmpty(),info?.address.orEmpty(),info?.port?.toUShort() ?: 22u,
        info?.user.orEmpty(),info?.directory.orEmpty(),true,host != null,30u,false)) }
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
    val valid = name.isNotBlank() && address.isNotBlank() && address.none(Char::isWhitespace) &&
        port.toIntOrNull() in 1..65535 && user.isNotBlank() && user.none(Char::isWhitespace) && directory.none(Char::isISOControl)
    val check = rememberCheck(host?.id)
    if (check.review != null) return check.Result(a)
    fun draft() = config.copy(name = name.trim(), address = address, port = port.toUShort(), user = user, directory = directory)
    val hasCredential = host?.identity?.let { it.hasPassword || it.publicKey != null } == true
    val moved = hasCredential && (config.address != address || config.port != port.toUShortOrNull() || config.user != user)
    var tried by remember { mutableStateOf(false) }
    ScreenScaffold(s(R.string.edit_remote), host?.let { s(R.string.workspace_ssh,it.name) } ?: s(R.string.add_host),a.back,
        trailing = { IconButton({ if (host?.config != null) deleting = true else pending() }) {
            Glyph(R.drawable.ic_ellipsis, description = s(if (host?.config != null) R.string.remove_host else R.string.more))
        } },
        actions = { BottomActions(s(R.string.save_host), { if (!valid || moved && !config.strict) tried = true else if (moved) check.test(draft()) else a.save(draft()) },
            s(R.string.test), { if (!valid || moved && !config.strict) tried = true else if (!a.preview) check.test(draft()) else if (info != null) a.go(Page.Trust) else pending() }, icon = R.drawable.ic_check, secondaryIcon = R.drawable.ic_activity) }) {
        SegmentedTabs(listOf(s(R.string.general),s(R.string.ssh),s(R.string.rdp),s(R.string.vnc)),if (ssh) 1 else 0) {
            if (it < 2) ssh = it == 1 else pending()
        }
        Spacer(Modifier.height(18.dp))
        check.Message()
        if (moved) Text(s(R.string.recheck_identity),style = Body,color = if (config.strict) Muted else Red)
        if (tried && !valid) Text(s(R.string.invalid),style = Body,color = Red)
        if (ssh) Ssh(a,host,config) { config = it } else {
            Card {
                Spacer(Modifier.height(1.dp))
                FieldRow(s(R.string.display_name),name,onValue = { name = it })
                FieldRow(s(R.string.hostname),address,onValue = { address = it })
                FieldRow(s(R.string.port),port,onValue = { port = it })
                FieldRow(s(R.string.user),user,onValue = { user = it })
                FieldRow(s(R.string.start_directory),directory,last = true,onValue = { directory = it }) {
                    IconButton(pending) { Glyph(R.drawable.ic_folder,Blue,description = s(R.string.start_directory)) }
                }
                Spacer(Modifier.height(10.dp))
            }
            if (host != null && host.config == null) {
                Spacer(Modifier.height(18.dp))
                Rows { ListRow(R.drawable.ic_server,host.os,info?.lastVerified.orEmpty(),Tone.Good,pending) {
                    Glyph(R.drawable.ic_refresh_cw,Green)
                } }
            }
        }
    }
}
