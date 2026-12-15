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

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun Power(a: Actions,host: Host,info: Remote,samples: Samples?) {
    var restart by remember { mutableStateOf(true) }
    var show by remember { mutableStateOf(false) }
    val action = s(if (restart) R.string.restart else R.string.shutdown)
    ScreenScaffold(s(R.string.power),s(R.string.workspace_ssh,host.name),a.back,
        actions = { BottomActions(s(if (restart) R.string.review_restart else R.string.review_shutdown),
            { show = true },s(R.string.cancel_run),a.back,true,if (restart) R.drawable.ic_refresh_cw else R.drawable.ic_power) }) {
        Card {
            ListRow(R.drawable.ic_server,host.name,s(R.string.up_detail,host.os,info.uptime),Tone.Good,large = true) {
                StatusChip(s(if (host.online) R.string.online else R.string.offline), if (host.online) Tone.Good else Tone.Quiet)
            }
        }
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.choose_action))
        Rows {
            for (reboot in listOf(true,false)) {
                ListRow(if (reboot) R.drawable.ic_refresh_cw else R.drawable.ic_power,
                    s(if (reboot) R.string.restart else R.string.shutdown),
                    s(if (reboot) R.string.reboot_remote else R.string.turn_off),
                    if (reboot) Tone.Info else Tone.Danger,{ restart = reboot }) {
                    if (restart == reboot) Glyph(R.drawable.ic_check,Blue)
                    else androidx.compose.material3.RadioButton(false,null)
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        KeyValueCard(s(R.string.sessions) to (samples?.sessions?.toString() ?: "–"),
            s(R.string.running_servers) to (samples?.servers?.count { it.running }?.toString() ?: "–"),
            s(R.string.jobs) to (samples?.jobs?.takeIf { it > 0 }?.let { s(R.string.in_progress,it) } ?: s(R.string.none)),
            highlight = Tone.Warn)
        Spacer(Modifier.height(18.dp))
        InfoBanner(Tone.Warn,s(R.string.disconnect_sessions),s(R.string.affects,host.name),R.drawable.ic_triangle_alert)
    }
    if (show) androidx.compose.material3.ModalBottomSheet(onDismissRequest = { show = false },containerColor = SurfaceColor) {
        Column(Modifier.padding(16.dp),Arrangement.spacedBy(18.dp)) {
            Text(if (restart) "systemctl reboot" else "systemctl poweroff",style = Mono,color = Ink)
            BottomActions(action,{ show = false; a.go(Page.Placeholder) },s(R.string.cancel_run),{ show = false },true)
        }
    }
}
