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
fun Review(a: Actions, server: Server) {
    val pending = { a.go(Page.Placeholder) }
    var expanded by remember { mutableStateOf(false) }
    var proot by remember { mutableStateOf(true) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val command = server.command
    ScreenScaffold(s(R.string.review_command), s(R.string.termux_crumb),a.back,
        actions = { BottomActions(s(R.string.once), pending, s(R.string.cancel_run), a.back, icon = R.drawable.ic_play) }) {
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
            FieldRow(s(R.string.directory),server.directory,last = true,onClick = pending) { Glyph(R.drawable.ic_folder,Blue) }
        }
        Spacer(Modifier.height(18.dp))
        MonoBlock(s(R.string.command), listOf("$ " + command,s(R.string.localhost,server.port))) {
            context.getSystemService(android.content.ClipboardManager::class.java)
                ?.setPrimaryClip(android.content.ClipData.newPlainText(null,command))
        }
        Spacer(Modifier.height(18.dp))
        InfoBanner(Tone.Warn,s(R.string.one_run),s(R.string.one_run_body))
    }
}
