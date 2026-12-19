package dev.serverlauncher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*

internal fun HttpTemplate.draft() = HttpDraft(name, method, address)

@Composable
internal fun HttpRoutes(a: Actions, saved: List<HttpTemplate>, statuses: Map<HttpTemplate, HttpStatus>,
                        loaded: Boolean, newRequest: (() -> Unit)? = null,
                        currentFilter: HttpRouteFilter? = null, updateFilter: ((HttpRouteFilter) -> Unit)? = null,
                        selection: HttpRouteSelection? = null, change: (HttpDraft) -> Unit) {
    var localFilter by remember { mutableStateOf(HttpRouteFilter()) }
    val filter = currentFilter ?: localFilter
    val method = filter.method
    fun select(next: HttpRouteFilter) { if (updateFilter != null) updateFilter(next) else localFilter = next }
    var menu by remember { mutableStateOf(false) }
    val allMethods = s(R.string.http_all_methods)
    SearchField(filter.query, s(R.string.http_search_requests), { select(filter.copy(query = it.take(128))) }) {
        Box {
            IconButton({ menu = true }) {
                Glyph(R.drawable.ic_sliders_horizontal, if (method == null) Dim else Blue,
                    description = s(R.string.http_filter_method, method ?: allMethods))
            }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(allMethods) }, { select(filter.copy(method = null)); menu = false })
                httpMethods.forEach { choice ->
                    DropdownMenuItem({ Text(choice) }, { select(filter.copy(method = choice)); menu = false })
                }
            }
        }
    }
    val listing = selection ?: remember(saved,statuses,filter) { visibleHttpRoutes(saved,statuses,filter) }
    val shown = listing.rows
    val recent = listing.latest
    val state = remember(filter) { LazyListState() }
    LazyColumn(Modifier.fillMaxSize(), state = state) {
        item {
            if (!a.preview && a.deviceWorkspace && a.servers.isNotEmpty()) LocalEndpoint(a, change)
            SectionHeader(s(R.string.http_saved_requests), s(R.string.http_new_request), newRequest)
            if (shown.isEmpty()) {
                val message = if (loaded && saved.isEmpty()) R.string.http_empty_requests
                    else if (loaded) R.string.http_no_matches else R.string.http_not_loaded
                Text(s(message), Modifier.padding(vertical = 8.dp), style = Body, color = Muted)
            }
        }
        itemsIndexed(shown, key = { _, entry -> entry.name }) { index, entry ->
            val top = if (index == 0) 20.dp else 0.dp
            val bottom = if (index == shown.lastIndex) 20.dp else 0.dp
            val status = statuses[entry]
            val tone = status?.tone ?: Tone.Info
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom)).background(SurfaceColor)) {
                ListRow(R.drawable.ic_globe, entry.name, entry.method + "  " + entry.address, tone, {
                    change(entry.draft())
                }) {
                    if (status == null) StatusChip(s(R.string.http_no_status), Tone.Quiet, dot = false)
                    else StatusChip(status.code.toString(), tone, dot = false)
                }
            }
        }
        if (recent != null) item {
            Spacer(Modifier.height(8.dp))
            SectionHeader(s(R.string.http_latest_saved_response))
            Card(color = Inset) {
                ListRow(R.drawable.ic_globe, recent.route.name, s(R.string.http_response_time, recent.status.elapsedMs),
                    recent.status.tone) {
                    StatusChip(recent.status.code.toString(), recent.status.tone, dot = false)
                }
            }
        }
        item {
            Spacer(Modifier.height(12.dp))
            HttpDirectNotice()
        }
    }
}

private val HttpStatus.tone get() = if (code in 200..299) Tone.Good else Tone.Warn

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
