package dev.serverlauncher.ui.nav

import android.view.ViewTreeObserver
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.VaultOwners

/** Presentation is anchored to this actual window; no drawer visibility or row scrolling starts work. */
@Composable
internal fun startupWorkspaceReachability(roster: WorkspaceProbeRoster?, enabled: Boolean, current: () -> Boolean):
    (Host) -> WorkspaceReachability {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateAsState()
    val lease by VaultLease.owners.state.collectAsState()
    val ticket = lease.id
    val view = LocalView.current
    val round = remember(ticket) { WorkspaceCheckRound(WorkspaceTcpProbe) }
    val optedIn = remember(ticket) { enabled }
    var focused by remember(view) { mutableStateOf(view.hasWindowFocus()) }
    DisposableEffect(round, view, lifecycle, roster) {
        val tree = view.viewTreeObserver
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { value ->
            if (!value) round.retire()
            focused = value
        }
        val events = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) round.retire()
        }
        tree.addOnWindowFocusChangeListener(focus)
        lifecycle.addObserver(events)
        focused = view.hasWindowFocus()
        onDispose {
            round.retire()
            if (tree.isAlive) tree.removeOnWindowFocusChangeListener(focus)
            lifecycle.removeObserver(events)
        }
    }
    fun owns() = optedIn && enabled && current() && VaultLease.current(ticket)
    fun foreground() = owns() && lifecycle.currentState == Lifecycle.State.RESUMED && focused &&
        view.isAttachedToWindow && view.hasWindowFocus()
    val ready = state == Lifecycle.State.RESUMED && lease.phase == VaultOwners.Phase.Open && foreground()
    LaunchedEffect(round, roster, ready) {
        if (roster != null && ready && foreground()) {
            // Delayed checks require the current vault and exact probe roster. Synchronous
            // window/lifecycle observers also retire the separate per-round permit.
            round.once(roster, roster.profiles, ::owns)
        } else round.retire()
    }
    return { host ->
        val config = host.config
        if (roster == null || config == null || !foreground()) WorkspaceReachability.Unknown
        else round.status(roster, WorkspaceProbeProfile(config, host.info?.fingerprint?.takeIf { it.isNotEmpty() }))
    }
}
