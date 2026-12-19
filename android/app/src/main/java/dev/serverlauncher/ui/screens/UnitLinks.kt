package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.LinkedUnitState
import uniffi.server_launcher_core.UnitView

private val linkSections = listOf(
    R.string.service_link_dependencies to listOf("Requires" to R.string.service_link_requires,
        "Wants" to R.string.service_link_wants, "BindsTo" to R.string.service_link_binds),
    R.string.service_link_reverse to listOf("RequiredBy" to R.string.service_link_required_by,
        "WantedBy" to R.string.service_link_wanted_by),
    R.string.service_link_order to listOf("After" to R.string.service_link_after, "Before" to R.string.service_link_before),
    R.string.service_link_other to listOf("Conflicts" to R.string.service_link_conflicts, "PartOf" to R.string.service_link_part_of),
)

/** See direct relationships and open one read-only detail in the same manager. */
@Composable
internal fun UnitLinks(a: Actions, user: Boolean, unit: String, refresh: Int,
                       showing: () -> Boolean) {
    val vault by VaultLease.owners.state.collectAsState()
    val connection = a.connection
    val session = a.verifiedSession
    val workspace = a.workspace
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ticket = vault.id
    key(workspace, connection, session, ticket, vault.phase, unit, user, refresh, a.covered, view, lifecycle) {
        val source = remoteRead(a, user to unit, refresh) { it.unitDetails(user, unit, UnitView.DEPENDENCIES) }
        val snapshot = remember(source.value) { source.value?.let { directUnitLinks(it, unit) } }
        val groups = remember(snapshot) { snapshot?.links.orEmpty().groupBy { it.kind } }
        val current by rememberUpdatedState(a)
        val stillShowing by rememberUpdatedState(showing)
        val latest by rememberUpdatedState(snapshot)
        val requestScope = rememberCoroutineScope()
        var focused by remember { mutableStateOf(view.hasWindowFocus()) }
        var job by remember { mutableStateOf<Job?>(null) }
        var selected by remember { mutableStateOf<UnitLink?>(null) }
        var result by remember { mutableStateOf<LinkedUnitState?>(null) }
        fun owns(origin: UnitLinksSnapshot) = stillShowing() && !current.preview && !current.covered &&
            current.workspace == workspace && connection != null && current.connection === connection &&
            session != null && VaultLease.current(ticket) && origin.canonical && latest === origin &&
            view.isAttachedToWindow && view.hasWindowFocus() &&
            lifecycle.currentState == Lifecycle.State.RESUMED && current.verifiedSession === session
        fun clear() {
            val pending = job
            job = null
            selected = null
            result = null
            pending?.cancel()
        }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { clear() }
        DisposableEffect(view) {
            val tree = view.viewTreeObserver
            val listener = ViewTreeObserver.OnWindowFocusChangeListener {
                focused = it
                if (!it) clear()
            }
            tree.addOnWindowFocusChangeListener(listener)
            focused = view.hasWindowFocus()
            onDispose {
                if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener)
                clear()
            }
        }
        fun read(link: UnitLink) {
            val peer = session ?: return
            val origin = snapshot ?: return
            if (job != null || !owns(origin) || link !in origin.links || !canReadUnitLink(unit, link.name)) return
            result = null
            selected = link
            val pending = requestScope.launch(start = CoroutineStart.LAZY) {
                val token = coroutineContext[Job]
                try {
                    if (!isActive || job !== token || !owns(origin)) return@launch
                    val reading = try {
                        peer.linkedUnitState(user, unit, link.kind, link.name).takeIf { it.name == link.name }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        null
                    }
                    if (job === token && isActive && owns(origin)) result = reading
                } finally {
                    if (job === token) job = null
                }
            }
            job = pending
            if (!pending.start()) clear()
        }

        val chosen = selected
        BackHandler(enabled = chosen != null) { clear() }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (chosen != null) {
                item {
                    TextButton(onClick = ::clear) { Text(s(R.string.service_link_back)) }
                    SectionHeader(s(R.string.service_link_related))
                    val reading = result
                    if (reading == null) {
                        Text(chosen.name, style = Label, color = Ink)
                        Text(s(if (job != null) R.string.service_loading else R.string.service_link_status_unavailable),
                            Modifier.padding(vertical = 8.dp), style = Body, color = Muted)
                    } else Card {
                        ListRow(R.drawable.ic_link, reading.name, reading.description.orEmpty(), serviceTone(reading.active),
                            wrapTitle = true) { StatusChip(reading.active, serviceTone(reading.active)) }
                        KeyValueCard(s(R.string.service_link_active) to reading.active,
                            s(R.string.service_link_substate) to reading.substate)
                    }
                }
            } else {
                item {
                    RemoteReadStatus(a, source)
                    WorkspaceNotice(s(R.string.service_links), s(R.string.service_link_read_hint))
                    if (source.value != null) {
                        when {
                            snapshot == null -> Text(s(R.string.service_link_snapshot_unavailable), style = Body, color = Muted)
                            !snapshot.canonical -> Text(s(R.string.service_link_snapshot_inexact), style = Body, color = Muted)
                            snapshot.links.isEmpty() -> Text(s(R.string.service_no_links), style = Body, color = Muted)
                        }
                    }
                }
                for ((section, directions) in linkSections) {
                    if (directions.none { groups[it.first].orEmpty().isNotEmpty() }) continue
                    item { SectionHeader(s(section)) }
                    for ((kind, title) in directions) {
                        val edges = groups[kind].orEmpty()
                        if (edges.isEmpty()) continue
                        item { Text(s(title), Modifier.padding(top = 4.dp), style = Label, color = Muted) }
                        items(edges, key = { "$kind:${it.name}" }) { link ->
                            val supported = snapshot?.canonical == true && canReadUnitLink(unit, link.name)
                            val enabled = supported && focused && job == null && vault.phase == VaultOwners.Phase.Open &&
                                snapshot?.let(::owns) == true
                            Card(radius = 16) {
                                ListRow(R.drawable.ic_link, link.name, s(if (supported) R.string.service_link_check
                                    else R.string.service_link_inert), Tone.Info, if (enabled) ({ read(link) }) else null,
                                    wrapTitle = true)
                            }
                        }
                    }
                }
            }
        }
    }
}
