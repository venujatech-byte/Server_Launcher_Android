package dev.serverlauncher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.filterJournal
import dev.serverlauncher.data.outputChunks
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.UnitView

/** Read only on the visible screen. The user controls following and each export. */
@Composable
internal fun ServiceJournal(a: Actions, user: Boolean, unit: String, refresh: Int, header: @Composable () -> Unit = {}) {
    var follow by remember(unit, user) { mutableStateOf(false) }
    val save = rememberTextExport("text/plain", "service-journal.txt")
    val state = remoteRead(a, user to unit, refresh, follow) { it.unitDetails(user, unit, UnitView.JOURNAL) }
    key(unit, user) { JournalOutput(a, state, follow, { follow = it }, save, header) }
}

@Composable
internal fun JournalOutput(a: Actions, state: RemoteRead<String>, follow: Boolean, setFollow: (Boolean) -> Unit,
                           save: (String) -> Unit, header: @Composable () -> Unit = {}) {
    var query by remember { mutableStateOf("") }
    var export by remember { mutableStateOf<String?>(null) }
    val text = state.value.orEmpty()
    val filter = query.trim()
    // Never let a previous result be displayed or exported while a new filter is being applied.
    val matching = if (filter.isEmpty()) text else key(text, filter) {
        produceState<String?>(null) {
            delay(120)
            value = withContext(Dispatchers.Default) { filterJournal(text, filter) }
        }.value
    }
    val chunks = remember(matching) { outputChunks(matching.orEmpty()) }
    val list = rememberLazyListState()
    LaunchedEffect(matching, follow) {
        if (follow && filter.isEmpty() && chunks.isNotEmpty()) list.scrollToItem(chunks.size + 2)
    }
    LaunchedEffect(follow) {
        if (follow) list.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) setFollow(false)
        }
    }
    LazyColumn(Modifier.fillMaxSize(), state = list) {
        item {
            header()
            ProjectSearch(query, s(R.string.service_search_journal)) { query = it }
            SectionHeader(s(R.string.service_journal_title))
            RemoteReadStatus(a, state)
        }
        stickyHeader {
            Row(Modifier.fillMaxWidth().background(Background).padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    Rows { ToggleRow(R.drawable.ic_refresh_cw, s(R.string.service_follow),
                        s(R.string.service_follow_hint), follow, setFollow) }
                }
                val enabled = !matching.isNullOrBlank()
                IconButton({ export = matching }, enabled = enabled) {
                    Glyph(R.drawable.ic_file_text, if (enabled) Blue else Dim, 20, s(R.string.service_save_journal))
                }
            }
        }
        outputBlocks(chunks)
        item {
            if (state.value != null && matching.isNullOrBlank()) {
                Text(s(if (matching == null) R.string.service_loading else R.string.service_empty_journal),
                    style = Body, color = Dim)
            } else Spacer(Modifier.height(1.dp))
        }
    }
    export?.let { snapshot ->
        AlertDialog(onDismissRequest = { export = null }, containerColor = SurfaceColor,
            title = { Text(s(R.string.service_save_journal)) },
            text = { Text(s(R.string.service_journal_privacy)) },
            dismissButton = { TextButton({ export = null }) { Text(s(R.string.cancel_run)) } },
            confirmButton = { TextButton({
                if (export != null) { export = null; save(snapshot) }
            }) { Text(s(R.string.console_save)) } })
    }
}
