package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException

/** The manager reports persistent startup links only; no file is opened or changed. */
@Composable
internal fun UnitStartupLinks(a: Actions, unit: String, revision: Int, current: () -> Boolean) {
    val host = a.verifiedSession ?: return
    if (a.preview || a.covered || a.deviceWorkspace ||
        !ordinaryService.matches(unit) || unit.firstOrNull()?.let { it in 'A'..'Z' || it in 'a'..'z' } != true) return
    val vault by VaultLease.owners.state.collectAsState()
    val ticket = vault.id
    val workspace = a.workspace
    val connection = a.connection
    val latest by rememberUpdatedState(a)
    val stillCurrent by rememberUpdatedState(current)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    key(host,workspace,connection,ticket,unit,revision,lifecycle) {
        var request by remember { mutableStateOf<Any?>(null) }
        var busy by remember { mutableStateOf(false) }
        var links by remember { mutableStateOf<List<String>?>(null) }
        fun clear() {
            request = null
            links = null
            busy = false
        }
        val focused = reviewWindowFocus(remember { Any() },::clear)
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { clear() }
        fun owns() = stillCurrent() && latest.workspace == workspace && latest.connection === connection &&
            latest.verifiedSession === host && !latest.preview && !latest.covered && !latest.deviceWorkspace &&
            VaultLease.current(ticket) && focused() && lifecycle.currentState == Lifecycle.State.RESUMED
        val reading = request
        LaunchedEffect(reading) {
            if (reading == null || !owns()) return@LaunchedEffect
            try {
                val result = host.unitStartupLinks(unit)
                if (request === reading && owns()) links = result
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (request === reading && owns()) links = null
            } finally {
                if (request === reading) busy = false
            }
        }
        Card {
            Column(Modifier.padding(14.dp),verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(s(R.string.service_startup_links),style = Label,color = Ink)
                Text(s(R.string.service_startup_links_hint),style = Body,color = Muted)
                TextButton(onClick = {
                    if (!busy && owns()) {
                        links = null
                        busy = true
                        request = Any()
                    }
                },enabled = !busy) { Text(s(R.string.service_startup_links_check)) }
                val observed = links
                when {
                    busy -> Text(s(R.string.service_loading),style = Body,color = Muted)
                    request == null -> Unit
                    observed == null -> Text(s(R.string.service_startup_links_unavailable),style = Body,color = Muted)
                    observed.isEmpty() -> Text(s(R.string.service_startup_links_empty),style = Body,color = Muted)
                    else -> observed.forEach { name -> Text(name,style = Mono,color = Ink) }
                }
            }
        }
    }
}
