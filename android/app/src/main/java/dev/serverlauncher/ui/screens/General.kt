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
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

@Composable
fun General(a: Actions, host: Host?, info: Remote?, ssh: Boolean, settings: @Composable () -> Unit) {
    val pending = { a.go(Page.Placeholder) }
    var name by remember { mutableStateOf(host?.name.orEmpty()) }
    var address by remember { mutableStateOf(info?.address.orEmpty()) }
    var port by remember { mutableStateOf(info?.port?.toString() ?: "22") }
    var user by remember { mutableStateOf(info?.user.orEmpty()) }
    var directory by remember { mutableStateOf(info?.directory.orEmpty()) }
    val valid = name.isNotBlank() && address.isNotBlank() && address.none(Char::isWhitespace) &&
        port.toIntOrNull() in 1..65535 && user.isNotBlank() && user.none(Char::isWhitespace) && directory.none(Char::isISOControl)
    var tried by remember { mutableStateOf(false) }
    ScreenScaffold(s(R.string.edit_remote), host?.let { s(R.string.workspace_ssh,it.name) } ?: s(R.string.add_host),a.back,
        trailing = { IconButton(pending) { Glyph(R.drawable.ic_ellipsis, description = s(R.string.more)) } },
        actions = { BottomActions(s(R.string.save_host), { if (valid) pending() else tried = true },
            s(R.string.test), { if (!valid) tried = true else if (info != null) a.go(Page.Trust) else pending() }, icon = R.drawable.ic_check, secondaryIcon = R.drawable.ic_activity) }) {
        SegmentedTabs(listOf(s(R.string.general),s(R.string.ssh),s(R.string.rdp),s(R.string.vnc)),if (ssh) 1 else 0) {
            a.go(when (it) { 0 -> Page.General; 1 -> Page.Ssh; else -> Page.Placeholder })
        }
        Spacer(Modifier.height(18.dp))
        if (tried && !valid) Text(s(R.string.invalid),style = Body,color = Red)
        if (ssh) settings() else {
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
            if (host != null) {
                Spacer(Modifier.height(18.dp))
                Rows { ListRow(R.drawable.ic_server,host.os,info?.lastVerified.orEmpty(),Tone.Good,pending) {
                    Glyph(R.drawable.ic_refresh_cw,Green)
                } }
            }
        }
    }
}
