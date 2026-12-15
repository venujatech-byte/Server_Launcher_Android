package dev.serverlauncher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.outputChunks
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.UnitView

internal class JournalFollow {
    var enabled by mutableStateOf(false)
    var seconds by mutableIntStateOf(5)
}

@Composable
private fun RefreshMenu(feed: JournalFollow) {
    var open by remember { mutableStateOf(false) }
    val label = s(R.string.service_refresh_period, feed.seconds)
    Box {
        TextButton({ open = true }, Modifier.semantics { contentDescription = label }) {
            Text(s(R.string.service_interval, feed.seconds), color = Blue)
        }
        DropdownMenu(open, { open = false }) {
            for (seconds in listOf(1, 2, 5, 10, 30, 60)) {
                DropdownMenuItem(text = { Text(s(R.string.service_interval, seconds)) }, onClick = {
                    feed.seconds = seconds
                    open = false
                })
            }
        }
    }
}

/** Read only on the visible screen. The user controls following and each export. */
@Composable
internal fun ServiceJournal(a: Actions, user: Boolean, unit: String, refresh: Int, header: @Composable () -> Unit = {}) {
    val feed = remember(unit, user) { JournalFollow() }
    val save = rememberTextExport("text/plain", "service-journal.txt")
    val state = remoteRead(a, user to unit, refresh, feed.enabled, feed.seconds) {
        it.unitDetails(user, unit, UnitView.JOURNAL)
    }
    key(unit, user) { JournalOutput(a, state, feed, save, header) }
}

@Composable
internal fun JournalOutput(a: Actions, state: RemoteRead<String>, feed: JournalFollow,
                           save: (String) -> Unit, header: @Composable () -> Unit = {}) {
    val follow = feed.enabled
    var query by remember { mutableStateOf("") }
    var export by remember { mutableStateOf<String?>(null) }
    val text = state.value.orEmpty()
    val filter = query.trim()
    val matching = filteredText(text, filter)
    val chunks = remember(matching) { outputChunks(matching.orEmpty()) }
    val list = rememberLazyListState()
    LaunchedEffect(matching, follow) {
        if (follow && filter.isEmpty() && chunks.isNotEmpty()) list.scrollToItem(chunks.size + 2)
    }
    LaunchedEffect(follow) {
        if (follow) list.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) feed.enabled = false
        }
    }
    LazyColumn(Modifier.fillMaxSize(), state = list) {
        item {
            header()
            OutputSearch(query, s(R.string.service_search_journal)) { query = it }
            SectionHeader(s(R.string.service_journal_title))
            RemoteReadStatus(a, state)
        }
        stickyHeader {
            Row(Modifier.fillMaxWidth().background(Background).padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clip(RoundedCornerShape(18.dp)).background(SurfaceColor)
                    .toggleable(follow, role = Role.Switch) { feed.enabled = it }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s(R.string.service_follow), style = Label, color = Ink)
                        Text(s(R.string.service_follow_hint), style = Small, color = Dim)
                    }
                    SwitchIndicator(follow)
                }
                RefreshMenu(feed)
                val enabled = !matching.isNullOrBlank()
                IconButton({ export = matching }, enabled = enabled) {
                    Glyph(R.drawable.ic_file_text, if (enabled) Blue else Dim, 20, s(R.string.service_save_journal))
                }
            }
        }
        outputBlocks(chunks)
        item {
            if (state.value != null && matching.isNullOrBlank()) {
                Text(s(if (matching == null) R.string.execution_filtering else R.string.service_empty_journal),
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
