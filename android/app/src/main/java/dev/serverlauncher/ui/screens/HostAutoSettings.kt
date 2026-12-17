package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.accountEndpoint
import dev.serverlauncher.data.hasVerifiedRoute
import dev.serverlauncher.ui.kit.FieldRow
import dev.serverlauncher.ui.kit.Rows
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import dev.serverlauncher.ui.theme.Body
import uniffi.server_launcher_core.HostAutoMode
import uniffi.server_launcher_core.setHostAutoMode

private fun HostAutoMode.label() = when (this) {
    HostAutoMode.DISABLED -> R.string.host_auto_off
    HostAutoMode.SAVED_SSH -> R.string.host_auto_saved_ssh
    HostAutoMode.TAILSCALE -> R.string.host_auto_tailscale
}

/** Authorizes one saved policy; never stores or derives a password, mode or token from a transient login. */
@Composable
internal fun HostAutoSettings(a: Actions, host: Host) {
    val owner = a.connection ?: return
    val config = host.config ?: return
    val pin = host.info?.fingerprint?.takeIf(String::isNotEmpty)
    val latest by rememberUpdatedState(a)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    fun exact() = !latest.preview && !latest.covered && latest.workspace == config.id &&
        latest.connection === owner && owner.host.config == config &&
        owner.host.info?.fingerprint?.takeIf(String::isNotEmpty) == pin
    if (!exact()) return
    val pinned = hasVerifiedRoute(config.strict,config.address,pin)
    val saved = host.hasSavedSshIdentity()
    val mode = effectiveHostAutoMode(host.autoMode,a.preferences.autoConnect,pinned && saved && !config.unlock)
    var show by remember(owner,config,pin) { mutableStateOf(false) }
    Rows { FieldRow(s(R.string.host_auto_title),s(mode.label()),last = true,onClick = {
        if (exact() && lifecycle.currentState == Lifecycle.State.RESUMED) show = true
    }) }
    if (!show) return
    AlertDialog(onDismissRequest = { show = false },properties = identityDialog,
        title = { Text(s(R.string.host_auto_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(accountEndpoint(config.address,config.port.toInt(),config.user),style = Body)
                Text(s(R.string.host_auto_explanation),style = Body)
                if (!pinned || config.unlock) Text(s(R.string.host_auto_requirements),style = Body)
                for (choice in HostAutoMode.entries) {
                    val available = when (choice) {
                        HostAutoMode.DISABLED -> true
                        HostAutoMode.SAVED_SSH -> pinned && saved && !config.unlock
                        HostAutoMode.TAILSCALE -> pinned && config.port.toInt() == 22 && !config.unlock
                    }
                    TextButton({
                        show = false
                        if (exact() && lifecycle.currentState == Lifecycle.State.RESUMED)
                            a.identity { setHostAutoMode(config,pin,choice) }
                    },enabled = available) { Text(s(choice.label())) }
                }
            }
        },
        confirmButton = { TextButton({ show = false }) { Text(s(R.string.cancel_run)) } })
}
