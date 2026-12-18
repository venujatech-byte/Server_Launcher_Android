package dev.serverlauncher.ui.screens

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigation.NavBackStackEntry
import dev.serverlauncher.R
import dev.serverlauncher.data.Connection
import dev.serverlauncher.data.SshReauth
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.VaultOwners
import dev.serverlauncher.data.hasVerifiedRoute
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Host
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import uniffi.server_launcher_core.HostAutoMode
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.Session
import uniffi.server_launcher_core.TailscaleCheck

internal fun effectiveHostAutoMode(explicit: HostAutoMode?, legacyOptIn: Boolean, eligibleForLegacy: Boolean) =
    explicit ?: if (legacyOptIn && eligibleForLegacy) HostAutoMode.SAVED_SSH else HostAutoMode.DISABLED

internal fun Host.hasSavedSshIdentity() =
    if (config?.passwordAuth == true) identity?.hasPassword == true else identity?.publicKey != null

internal data class HostAutoControls(
    val managed: Boolean = false, val retry: (() -> Unit)? = null, val blocked: Int = 0,
    val reconnecting: Boolean = false,
)

internal data class TailscaleArrival(
    val ready: Boolean, val retries: Int, val sameOwner: () -> Boolean, val admit: () -> Boolean,
)

/** The current resumed workspace destination owns initial admission and bounded recovery. */
@Composable
internal fun HostAutoConnect(
    a: Actions, connection: Connection?, enabled: Boolean,
    tailscale: suspend (HostConfig,String,TailscaleCheck) -> Session,
): HostAutoControls {
    val owner = connection ?: return HostAutoControls()
    val host = owner.host
    val config = host.config ?: return HostAutoControls()
    val pin = host.info?.fingerprint
    val pinned = hasVerifiedRoute(config.strict,config.address,pin)
    val configured = host.hasSavedSshIdentity()
    val mode = effectiveHostAutoMode(host.autoMode,a.preferences.autoConnect,configured && pinned && !config.unlock)
    if (mode == HostAutoMode.DISABLED || a.preview) return HostAutoControls()
    val blocked = when {
        !pinned -> R.string.trust_needed
        config.unlock -> R.string.unlock_needed
        mode == HostAutoMode.SAVED_SSH && !configured ->
            if (config.passwordAuth) R.string.ssh_password_required else R.string.missing_identity
        mode == HostAutoMode.TAILSCALE && config.port.toInt() != 22 -> R.string.tail_port
        else -> 0
    }
    if (blocked != 0) return HostAutoControls(managed = true,blocked = blocked)
    val activity = LocalActivity.current as? ComponentActivity ?: return HostAutoControls(managed = true)
    val route = LocalLifecycleOwner.current as? NavBackStackEntry ?: return HostAutoControls(managed = true)
    val nav = LocalPickerNavigation.current ?: return HostAutoControls(managed = true)
    val window = LocalWindowInfo.current
    val activityState by activity.lifecycle.currentStateAsState()
    val routeState by route.lifecycle.currentStateAsState()
    val vault by VaultLease.owners.state.collectAsState()
    val ticket = remember(owner) { if (vault.phase == VaultOwners.Phase.Open) vault.id else 0L }
    val current by rememberUpdatedState(a)
    val currentEnabled by rememberUpdatedState(enabled)
    val scope = rememberCoroutineScope()
    var retries by remember(owner,mode) { mutableIntStateOf(0) }
    fun sameOwner() = currentEnabled && !current.preview && !current.covered &&
        current.connection === owner && current.workspace == config.id &&
        effectiveHostAutoMode(host.autoMode,current.preferences.autoConnect,configured && pinned && !config.unlock) == mode &&
        nav.currentBackStackEntry === route && VaultLease.current(ticket)
    fun foreground() = sameOwner() && window.isWindowFocused &&
        activity.lifecycle.currentState == Lifecycle.State.RESUMED &&
        route.lifecycle.currentState == Lifecycle.State.RESUMED
    val ready = activityState == Lifecycle.State.RESUMED && routeState == Lifecycle.State.RESUMED &&
        vault.id == ticket && foreground()
    if (mode == HostAutoMode.SAVED_SSH) LaunchedEffect(owner,ready) {
        if (ready && foreground() && owner.claimAutomatic())
            owner.load(refresh = true,autoForeground = ::foreground)
    } else TailscaleSsh(a,owner,tailscale,autoBrowser = true,automatic = TailscaleArrival(ready,retries,::sameOwner,::foreground))
    val expected = if (mode == HostAutoMode.TAILSCALE) SshReauth.Tailscale else SshReauth.Saved
    var reconnecting by remember(owner,mode) { mutableStateOf(false) }
    LaunchedEffect(owner,ready,mode) {
        if (!ready) return@LaunchedEffect
        try {
            while (isActive && foreground()) {
                if (owner.needsAutomaticRecovery(expected)) {
                    reconnecting = true
                    delay(600)
                    if (foreground() && owner.claimAutomaticRecovery(expected)) {
                        if (mode == HostAutoMode.TAILSCALE) retries++
                        else owner.load(refresh = true,autoForeground = ::foreground)
                    }
                    reconnecting = false
                }
                // Local handle state only; this does not send a host command or ping.
                delay(2_000)
            }
        } finally { reconnecting = false }
    }
    fun idleForRetry() = !owner.busy && !reconnecting && owner.error != R.string.trust_needed
    val retry: (() -> Unit)? = if (owner.automaticStarted && a.verifiedSession == null && ready && idleForRetry()) ({
        if (foreground() && current.verifiedSession == null && idleForRetry()) {
            if (mode == HostAutoMode.TAILSCALE) retries++
            else scope.launch(start = CoroutineStart.UNDISPATCHED) { owner.load(refresh = true,autoForeground = ::foreground) }
        }
    }) else null
    return HostAutoControls(managed = true,retry = retry,reconnecting = reconnecting)
}
