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

data class Remote(val address: String, val port: Int, val user: String, val directory: String,
    val uptime: String, val services: String, val verified: Boolean, val lastVerified: String, val fingerprint: String)

@Composable
fun Overview(a: Actions, host: Host, info: Remote) {
    val pending = { a.go(Page.Placeholder) }
    val check = rememberCheck(host.id)
    if (check.review != null) return check.Result(a)
    val test = { host.config?.let { check.test(it) } ?: a.go(Page.Trust) }
    ScreenScaffold(host.name,s(R.string.ssh_os,host.os),a.back,
        trailing = { IconButton(test) { Glyph(R.drawable.ic_refresh_cw, description = s(R.string.refresh)) } }) {
        check.Message()
        if (host.config?.strict == false) InfoBanner(Tone.Danger, s(R.string.unchecked), s(R.string.unchecked_detail))
        Card {
            ListRow(R.drawable.ic_server,host.name,s(R.string.address,info.address,info.port),Tone.Good,large = true) {
                HostStatus(host)
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(s(R.string.latency_label),host.detail,Modifier.weight(1f),Green)
            StatTile(s(R.string.uptime),info.uptime,Modifier.weight(1f))
            StatTile(s(R.string.services),info.services,Modifier.weight(1f))
        }
        Spacer(Modifier.height(18.dp))
        Shortcuts(a)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuickTile(R.drawable.ic_network,s(R.string.listeners),Cyan,Modifier.weight(1f)) { a.go(Page.Listeners) }
            QuickTile(R.drawable.ic_chart_line,s(R.string.sensors),Green,Modifier.weight(1f),pending)
            QuickTile(R.drawable.ic_box,s(R.string.docker),Blue,Modifier.weight(1f),pending)
        }
        Spacer(Modifier.height(18.dp))
        Rows {
            ListRow(R.drawable.ic_shield,s(if (info.verified) R.string.verified else R.string.unchecked),
                if (info.verified) s(R.string.saved_key) else if (info.fingerprint.isNotEmpty()) s(R.string.saved_fingerprint) else "–",if (info.verified) Tone.Good else Tone.Danger,
                test) { Glyph(if (info.verified) R.drawable.ic_check else R.drawable.ic_triangle_alert,
                    if (info.verified) Green else Red) }
            ListRow(R.drawable.ic_settings,s(R.string.edit_remote),s(R.string.edit_detail),onClick = { a.go(Page.General) })
            ListRow(R.drawable.ic_power,s(R.string.power),s(R.string.power_sub),Tone.Danger,{ a.go(Page.Power) })
        }
    }
}
