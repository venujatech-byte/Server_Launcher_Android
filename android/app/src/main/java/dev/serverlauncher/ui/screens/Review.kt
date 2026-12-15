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
import uniffi.server_launcher_core.SavedServer
import uniffi.server_launcher_core.termuxSpec
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

@Composable
fun Review(a: Actions, server: Server) {
    val pending = { a.go(Page.Placeholder) }
    var expanded by remember { mutableStateOf(false) }
    val app = a.integration
    var proot by remember { mutableStateOf(a.preview) }
    var choosing by remember { mutableStateOf(false) }
    var directory by remember(server) { mutableStateOf(server.directory) }
    var sent by remember { mutableStateOf(false) }
    if (choosing) ProjectPicker(a,false,{ choosing = false }) { directory = it }
    val spec = remember(server,directory,proot) {
        if (app == null) null else termuxSpec(SavedServer(server.name,server.port.toUShort(),directory,server.command),proot)
    }
    val launch: () -> Unit = {
        if (app == null) pending()
        else if (!sent && spec != null) {
            sent = app.foreground(spec)
            if (sent) a.back()
        }
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val command = spec?.let { (listOf(it.path) + it.arguments).joinToString(" ") } ?: server.command
    val projectPath = if (proot && spec != null) spec.arguments.zipWithNext().firstOrNull { it.first == "--work-dir" }?.second else spec?.workdir
    val details = if (app == null) s(R.string.localhost,server.port) else s(R.string.port_detail,"Node.js",server.port)
    ScreenScaffold(s(R.string.review_command), s(R.string.termux_crumb),a.back,
        actions = { BottomActions(s(R.string.once), launch, s(R.string.cancel_run), a.back, icon = R.drawable.ic_play) }) {
        Card { ListRow(server.icon,s(R.string.preview),s(R.string.saved_server,server.name),large = true) }
        Spacer(Modifier.height(18.dp))
        Rows {
            Box {
                FieldRow(s(R.string.run_with),s(if (proot) R.string.termux_debian else R.string.termux),
                    onClick = { expanded = true }) { Glyph(R.drawable.ic_chevron_down,Blue) }
                androidx.compose.material3.DropdownMenu(expanded, { expanded = false }) {
                    listOf(R.string.termux,R.string.debian).forEachIndexed { i,label ->
                        androidx.compose.material3.DropdownMenuItem({ Text(s(label)) }, { proot = i == 1; expanded = false })
                    }
                }
            }
            Spacer(Modifier.height(1.dp))
            FieldRow(s(R.string.directory),projectPath ?: directory,last = true,onClick = { if (app == null) pending() else choosing = true }) { Glyph(R.drawable.ic_folder,Blue) }
        }
        Spacer(Modifier.height(18.dp))
        MonoBlock(s(R.string.command), listOf("$ " + command,details)) {
            context.getSystemService(android.content.ClipboardManager::class.java)
                ?.setPrimaryClip(android.content.ClipData.newPlainText(null,command))
        }
        Spacer(Modifier.height(18.dp))
        InfoBanner(Tone.Warn,s(R.string.one_run),s(if (app == null) R.string.one_run_body else R.string.project_warning))
    }
}
