package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*

internal class HttpStatus(val code: Int, val elapsedMs: Long)

@Composable
internal fun HttpRoutes(a: Actions, saved: List<HttpTemplate>, statuses: Map<HttpTemplate, HttpStatus>,
                        loaded: Boolean, change: (HttpDraft) -> Unit) {
    var filter by remember { mutableStateOf("") }
    SearchField(filter, "Search saved requests", { filter = it.take(128) })
    val shown = remember(saved, filter) {
        if (filter.isEmpty()) saved else saved.filter {
            it.name.contains(filter, true) || it.address.contains(filter, true)
        }
    }
    val state = remember(filter) { LazyListState() }
    LazyColumn(Modifier.fillMaxSize(), state = state, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            if (!a.preview && a.deviceWorkspace && a.servers.isNotEmpty()) LocalEndpoint(a, change)
            SectionHeader("Saved routes")
            if (shown.isEmpty()) Text(if (loaded && saved.isEmpty()) "Save a route to use it again."
                else if (loaded) "No matching requests." else "No requests loaded.", style = Body, color = Muted)
        }
        items(shown) { entry ->
            Card {
                ListRow(R.drawable.ic_globe, entry.name, entry.method + "  " + entry.address, Tone.Info, {
                    change(HttpDraft(entry.name, entry.method, entry.address))
                }) {
                    val status = statuses[entry]
                    if (status == null) Glyph(R.drawable.ic_chevron_right, Dim, 16)
                    else Column {
                        StatusChip(status.code.toString(), if (status.code in 200..299) Tone.Good else Tone.Warn)
                        Text(status.elapsedMs.toString() + " ms", style = Small, color = Muted)
                    }
                }
            }
        }
        item {
            Spacer(Modifier.height(10.dp))
            InfoBanner(Tone.Info, "Direct connection", "Requests leave this phone, not an SSH host. Localhost means this phone. Other apps can listen there. Redirects are not followed.")
        }
    }
}

@Composable
private fun LocalEndpoint(a: Actions, change: (HttpDraft) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }) { Text("Use a local project") }
        DropdownMenu(open, { open = false }, Modifier.heightIn(max = 300.dp)) {
            a.servers.forEach { item ->
                DropdownMenuItem({ Text(item.name + " · " + item.port) }, {
                    open = false
                    change(HttpDraft(item.name, address = "http://127.0.0.1:" + item.port + "/"))
                })
            }
        }
    }
}
