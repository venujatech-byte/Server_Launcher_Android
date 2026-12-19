package dev.serverlauncher.ui.screens

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.data.Snippet
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.Actions
import uniffi.server_launcher_core.SavedServer

internal class ProjectLiveCommands(val showing: Boolean, val review: (Snippet) -> Unit)
private class ProjectLiveReview(val request: WorkRequest,val owns: () -> Boolean)
private class ProjectLiveResult(val output: ExecutionOutput,val owns: () -> Boolean)

/** One reviewed action on the selected project's live SSH route, not a persistent log or terminal. */
@Composable
internal fun projectLiveCommands(a: Actions, server: SavedServer, subtitle: String,
                                 finished: () -> Unit): ProjectLiveCommands? {
    if (a.preview || a.covered || a.deviceWorkspace) return null
    val connection = a.connection ?: return null
    val session = a.verifiedSession ?: return null
    val route = FileScope.current(a)
    val owner = LocalLifecycleOwner.current
    val nav = LocalPickerNavigation.current
    val entry = owner as? NavBackStackEntry
    val latest by rememberUpdatedState(a)
    val vault by VaultLease.owners.state.collectAsState()
    val ticket = vault.id
    val selected = remember(server) { server.copy() }
    val closed by rememberUpdatedState(finished)
    return key(owner,nav,connection,session,route,ticket,selected) {
        val windowOwner = remember { Any() }
        var lease by remember { mutableStateOf<Any?>(null) }
        var pending by remember { mutableStateOf<ProjectLiveReview?>(null) }
        var result by remember { mutableStateOf<ProjectLiveResult?>(null) }
        fun discard() { lease = null; pending = null; result = null }
        val focused = reviewWindowFocus(windowOwner,::discard)
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { discard() }
        DisposableEffect(Unit) { onDispose { discard() } }

        fun foreground() = owner.lifecycle.currentState == Lifecycle.State.RESUMED && focused() &&
            (nav == null || entry != null && nav.currentBackStackEntry === entry) &&
            VaultLease.current(ticket) && !latest.preview && !latest.covered && latest.workspace == a.workspace &&
            latest.connection === connection && latest.verifiedSession === session && FileScope.current(latest) == route &&
            latest.servers.firstOrNull { it.port == selected.port } == selected
        val review: (Snippet) -> Unit = { item ->
            if (lease == null && foreground() && item.directory == selected.cwd &&
                item.valid(script = false,saving = false)) {
                val reviewedVisit = Any()
                lease = reviewedVisit
                fun owns() = lease === reviewedVisit && foreground()
                pending = ProjectLiveReview(consoleLiveRequest(a,item,ActivityKind.Command,::owns),::owns)
            }
        }
        val ready = pending
        val receipt = result
        val live = ready != null && ready.owns()
        val completed = receipt != null && receipt.owns()
        LaunchedEffect(ready,receipt,live,completed) {
            if ((ready != null && !live && pending === ready) ||
                (receipt != null && !completed && result === receipt)) discard()
        }
        if (receipt != null && completed) ExecutionResult(subtitle,receipt.output) {
            if (result === receipt) { discard(); closed() }
        } else if (ready != null && live) WorkReview(a,subtitle,ready.request,requireWindowFocus = true) { output ->
            if (pending === ready) {
                pending = null
                if (output != null && ready.owns()) result = ProjectLiveResult(output,ready.owns)
                else discard()
            }
        }
        ProjectLiveCommands(live || completed,review)
    }
}
