package dev.serverlauncher.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import kotlinx.coroutines.launch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.hasVerifiedRoute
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
import uniffi.server_launcher_core.connectTailscaleAutomatically

data class Remote(val address: String, val port: Int, val user: String, val directory: String,
    val uptime: String, val services: String, val verified: Boolean, val lastVerified: String, val fingerprint: String)

@Composable
fun Overview(a: Actions, host: Host, info: Remote,
             tailscale: suspend (HostConfig, String, TailscaleCheck) -> Session = ::connectTailscale) =
    RemoteOverview(a, host, info, home = false, linked = a.integration?.linked == true, tailscale = tailscale)

@Composable
internal fun RemoteOverview(a: Actions, host: Host, info: Remote, home: Boolean, linked: Boolean,
                            automaticTailscale: suspend (HostConfig,String,TailscaleCheck) -> Session = ::connectTailscaleAutomatically,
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
    val adopted = a.verifiedSession
    val connected = adopted != null
    val checking = check.message == R.string.testing
    val prompt = rememberSshPassword(a, password && !verify && !connected && !checking &&
        host.config == connection?.host?.config && info.fingerprint == connection?.host?.info?.fingerprint,
        save = { target, pin, bytes -> setSshPassword(target,pin,bytes) }, authenticate = ::connectWithPassword)
    val auto = HostAutoConnect(a,connection,!verify && !checking &&
        host.config == connection?.host?.config && info.fingerprint == connection?.host?.info?.fingerprint,automaticTailscale)
    fun connect() {
        val run: () -> Unit = { scope.launch { connection?.load(true,unlocked = true) } }
        if (host.config?.unlock == true) a.unlock(run) else run()
    }
    val refresh: () -> Unit = {
        when {
            checking || connection?.busy == true -> Unit
            connection == null || verify -> test()
            auto.managed -> {
                if (adopted != null) scope.launch { connection.refreshAdopted(adopted) }
                else auto.retry?.invoke()
                Unit
            }
            !connected && !configured -> if (password) prompt() else a.go(Page.Ssh)
            else -> connect()
        }
    }
    ScreenScaffold(host.name, s(R.string.ssh_os, host.os), if (home) a.panel else a.back,
        leading = if (home) R.drawable.ic_server else R.drawable.ic_arrow_left, flushBottom = home,
        trailing = { IconButton(refresh) { Glyph(R.drawable.ic_refresh_cw, description = s(R.string.refresh)) } }) {
        check.Message()
        if (connection != null) {
            if (auto.reconnecting || connection.busy) Text(s(if (auto.reconnecting) R.string.ssh_reconnecting else R.string.connecting),style = Body,color = Blue)
            else if (connection.error != 0) Text(s(connection.error),style = Body,color = Red)
            else if (!password && !configured && !verify && !connected && host.config?.port?.toInt() != 22)
                Text(s(R.string.missing_identity),style = Body,color = Muted)
            if (!a.preview && !connection.busy && !connected && !checking) {
                when {
                    verify -> BottomActions(s(R.string.verify_host), test, icon = R.drawable.ic_shield)
                    auto.managed -> {
                        if (auto.blocked != 0) Text(s(auto.blocked),style = Body,color = Muted)
                        auto.retry?.let { BottomActions(s(R.string.host_auto_retry),it) }
                    }
                    password && configured -> BottomActions(s(R.string.ssh_use_saved), ::connect,
                        s(R.string.ssh_enter_password), prompt, icon = R.drawable.ic_key)
                    password -> BottomActions(s(R.string.ssh_enter_password), prompt, icon = R.drawable.ic_key)
                    else -> BottomActions(s(if (configured) R.string.ssh_connect else R.string.authentication), refresh)
                }
                Spacer(Modifier.height(12.dp))
            }
            if (!auto.managed && !verify && !checking && host.config == connection.host.config &&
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
        OverviewStats(host, info, overviewUptime(a, info.uptime))
        Spacer(Modifier.height(18.dp))
        WorkspaceTools(a, remote = true)
        Spacer(Modifier.height(18.dp))
        SectionHeader(s(R.string.home_host_controls))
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
        PhoneActions(a, linked)
    }
}

@Composable
private fun OverviewStats(host: Host, info: Remote, uptime: String) {
    val stats = listOf(
        Triple(s(R.string.latency_label), host.detail, Green),
        Triple(s(R.string.uptime), uptime, Ink),
        Triple(s(R.string.services), info.services, Ink)
    )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth < 290.dp * LocalDensity.current.fontScale) 1 else 3
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            stats.chunked(columns).forEach { group ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    group.forEach { (label, value, color) ->
                        StatTile(label, value, Modifier.weight(1f), color, singleLine = true)
                    }
                }
            }
        }
    }
}
