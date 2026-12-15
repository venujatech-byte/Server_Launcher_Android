package dev.serverlauncher.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import kotlinx.coroutines.launch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.*
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.hasVerifiedRoute
import dev.serverlauncher.data.mayConnectAutomatically
import dev.serverlauncher.data.validRemoteAddress
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*

data class Remote(val address: String, val port: Int, val user: String, val directory: String,
    val uptime: String, val services: String, val verified: Boolean, val lastVerified: String, val fingerprint: String)

@Composable
fun Overview(a: Actions, host: Host, info: Remote) {
    val check = rememberCheck(host.id)
    if (check.review != null) return check.Result(a)
    val test = {
        val config = host.config
        when {
            config == null -> a.go(Page.Trust)
            !validRemoteAddress(config.address) -> a.go(Page.General)
            else -> check.test(config.copy(strict = true))
        }
    }
    val connection = a.connection
    val scope = rememberCoroutineScope()
    val configured = if (host.config?.passwordAuth == true) host.identity?.hasPassword == true else host.identity?.publicKey != null
    val pinned = hasVerifiedRoute(host.config?.strict == true, info.address, info.fingerprint)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val autoConnect = a.preferences.autoConnect
    LaunchedEffect(connection,lifecycle,autoConnect,a.covered) {
        if (!a.covered && mayConnectAutomatically(autoConnect, configured, pinned, host.config?.unlock != false))
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { connection?.load(true) }
    }
    fun connect() {
        val run: () -> Unit = { scope.launch { connection?.load(true,unlocked = true) } }
        if (host.config?.unlock == true) a.unlock(run) else run()
    }
    val refresh: () -> Unit = {
        when {
            connection == null || !pinned || connection.error == R.string.trust_needed -> test()
            !configured -> a.go(Page.Ssh)
            !connection.busy -> connect()
        }
    }
    ScreenScaffold(host.name,s(R.string.ssh_os,host.os),a.back,
        trailing = { IconButton(refresh) { Glyph(R.drawable.ic_refresh_cw, description = s(R.string.refresh)) } }) {
        check.Message()
        if (connection != null) {
            if (connection.busy) Text(s(R.string.connecting),style = Body,color = Blue)
            else if (connection.error != 0) Text(s(connection.error),style = Body,color = Red)
            else if (host.config?.unlock == true && connection.session == null) TextButton(refresh) { Text(s(R.string.unlock_needed)) }
            else if (!configured) Text(s(R.string.missing_identity),style = Body,color = Muted)
        }
        if (!a.preview && !pinned) InfoBanner(Tone.Warn, s(R.string.unchecked), s(R.string.trust_needed))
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
            QuickTile(R.drawable.ic_chart_line,s(R.string.sensors),Green,Modifier.weight(1f)) { a.go(Page.System) }
            QuickTile(R.drawable.ic_box,s(R.string.docker),Blue,Modifier.weight(1f)) { a.go(Page.Docker) }
        }
        Spacer(Modifier.height(18.dp))
        Rows {
            ListRow(R.drawable.ic_shield,s(if (info.verified) R.string.verified else R.string.unchecked),
                if (info.verified) s(if (a.preview) R.string.saved_key else R.string.saved_fingerprint) else if (info.fingerprint.isNotEmpty()) s(R.string.saved_fingerprint) else "–",if (info.verified) Tone.Good else Tone.Danger,
                test) { Glyph(if (info.verified) R.drawable.ic_check else R.drawable.ic_triangle_alert,
                    if (info.verified) Green else Red) }
            ListRow(R.drawable.ic_settings,s(R.string.edit_remote),s(R.string.edit_detail),onClick = { a.go(Page.General) })
            ListRow(R.drawable.ic_power,s(R.string.power),s(R.string.power_sub),Tone.Danger,{ a.go(Page.Power) })
        }
    }
}
