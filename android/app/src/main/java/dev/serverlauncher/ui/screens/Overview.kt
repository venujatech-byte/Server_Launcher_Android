package dev.serverlauncher.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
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
import uniffi.server_launcher_core.connectWithPassword
import uniffi.server_launcher_core.setSshPassword
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.Session
import uniffi.server_launcher_core.TailscaleCheck
import uniffi.server_launcher_core.connectTailscale

data class Remote(val address: String, val port: Int, val user: String, val directory: String,
    val uptime: String, val services: String, val verified: Boolean, val lastVerified: String, val fingerprint: String)

@Composable
fun Overview(a: Actions, host: Host, info: Remote,
             tailscale: suspend (HostConfig, String, TailscaleCheck) -> Session = ::connectTailscale) {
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
    val password = host.config?.passwordAuth == true
    val configured = if (password) host.identity?.hasPassword == true else host.identity?.publicKey != null
    val pinned = hasVerifiedRoute(host.config?.strict == true, info.address, info.fingerprint)
    val verify = !pinned || connection?.error == R.string.trust_needed
    val connected = a.verifiedSession != null
    val checking = check.message == R.string.testing
    val prompt = rememberSshPassword(a, password && !verify && !connected && !checking &&
        host.config == connection?.host?.config && info.fingerprint == connection?.host?.info?.fingerprint,
        save = { target, pin, bytes -> setSshPassword(target,pin,bytes) }, authenticate = ::connectWithPassword)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val autoConnect = a.preferences.autoConnect
    LaunchedEffect(connection,lifecycle,autoConnect,a.covered) {
        if (!a.covered && mayConnectAutomatically(autoConnect, configured, pinned, host.config?.unlock != false))
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { if (connection?.error == 0) connection.load(true) }
    }
    fun connect() {
        val run: () -> Unit = { scope.launch { connection?.load(true,unlocked = true) } }
        if (host.config?.unlock == true) a.unlock(run) else run()
    }
    val refresh: () -> Unit = {
        when {
            checking || connection?.busy == true -> Unit
            connection == null || verify -> test()
            !connected && !configured -> if (password) prompt() else a.go(Page.Ssh)
            else -> connect()
        }
    }
    ScreenScaffold(host.name,s(R.string.ssh_os,host.os),a.back,
        trailing = { IconButton(refresh) { Glyph(R.drawable.ic_refresh_cw, description = s(R.string.refresh)) } }) {
        check.Message()
        if (connection != null) {
            if (connection.busy) Text(s(R.string.connecting),style = Body,color = Blue)
            else if (connection.error != 0) Text(s(connection.error),style = Body,color = Red)
            else if (!password && !configured && !verify && !connected && host.config?.port?.toInt() != 22)
                Text(s(R.string.missing_identity),style = Body,color = Muted)
            if (!a.preview && !connection.busy && !connected && !checking) {
                when {
                    verify -> BottomActions(s(R.string.verify_host), test, icon = R.drawable.ic_shield)
                    password && configured -> BottomActions(s(R.string.ssh_use_saved), ::connect,
                        s(R.string.ssh_enter_password), prompt, icon = R.drawable.ic_key)
                    password -> BottomActions(s(R.string.ssh_enter_password), prompt, icon = R.drawable.ic_key)
                    else -> BottomActions(s(if (configured) R.string.ssh_connect else R.string.authentication), refresh)
                }
                Spacer(Modifier.height(12.dp))
            }
            if (!verify && !checking && host.config == connection.host.config &&
                info.fingerprint == connection.host.info?.fingerprint)
                TailscaleSsh(a,connection,tailscale,autoBrowser = true)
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
        val savedKey = !a.preview && !verify
        val keyTitle = when {
            info.verified -> R.string.verified
            savedKey -> R.string.saved_ssh_host_key
            else -> R.string.unchecked
        }
        val keyTone = when (keyTitle) {
            R.string.verified -> Tone.Good
            R.string.saved_ssh_host_key -> Tone.Info
            else -> Tone.Danger
        }
        Rows {
            ListRow(R.drawable.ic_shield,s(keyTitle),
                if (a.preview && info.verified) s(R.string.saved_key)
                else if (info.verified || info.fingerprint.isNotEmpty()) s(R.string.saved_fingerprint) else "–",
                keyTone,test) {
                Glyph(when (keyTone) {
                    Tone.Good -> R.drawable.ic_check
                    Tone.Info -> R.drawable.ic_key
                    else -> R.drawable.ic_triangle_alert
                },keyTone.fg)
            }
            ListRow(R.drawable.ic_settings,s(R.string.edit_remote),s(R.string.edit_detail),onClick = { a.go(Page.General) })
            ListRow(R.drawable.ic_power,s(R.string.power),s(R.string.power_sub),Tone.Danger,{ a.go(Page.Power) })
        }
    }
}
