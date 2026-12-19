package dev.serverlauncher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import dev.serverlauncher.R
import dev.serverlauncher.data.SystemdJournalLine
import dev.serverlauncher.data.formatSystemdJournal
import dev.serverlauncher.data.outputChunks
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.Glyph
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun SystemdJournal(
    a: Actions, state: RemoteRead<String>, feed: JournalFollow, matching: String?,
    filterActive: Boolean, query: String, change: (String) -> Unit, modifier: Modifier,
    snapshotOnly: Boolean = false,
) {
    var formatted by remember { mutableStateOf(true) }
    val sample = matching?.takeUnless { it.isBlank() }
    val rows = if (formatted && sample != null) key(sample) {
        produceState<List<SystemdJournalLine>?>(null) {
            value = withContext(Dispatchers.Default) { formatSystemdJournal(sample).orEmpty() }
        }.value
    } else null
    val fallback = formatted && rows?.isEmpty() == true
    val raw = !formatted || fallback
    val chunks = remember(matching,raw) { if (raw) outputChunks(matching.orEmpty()) else emptyList() }
    val list = rememberLazyListState()
    val count = if (raw) chunks.size else rows?.size ?: 0
    if (!snapshotOnly) FollowJournalTail(list,feed,matching,filterActive,if (fallback) count else count - 1)
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.getDefault()
    val day = remember(locale) { DateTimeFormatter.ofPattern("dd MMM uuuu",locale) }
    Column(modifier.fillMaxWidth(),verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutputSearch(query,s(R.string.service_search_journal),change)
        Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(s(R.string.service_journal),Modifier.semantics { heading() },style = Section,color = Ink)
                Text(s(if (raw) R.string.service_journal_original_limit else R.string.service_journal_utc_limit),
                    style = Small,color = Muted)
            }
            if (snapshotOnly) TextButton({ formatted = !formatted }) {
                Text(s(if (formatted) R.string.service_journal_raw else R.string.service_journal_formatted))
            } else JournalViewMenu(formatted) { formatted = it }
        }
        if (!snapshotOnly) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(SurfaceColor),
            verticalAlignment = Alignment.CenterVertically) {
            JournalFollowSwitch(feed,s(if (feed.enabled) R.string.service_follow_hint else R.string.off),
                Modifier.weight(1f))
            JournalIntervalMenu(feed)
        }
        RemoteReadStatus(a,state)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Inset),state = list,
            contentPadding = if (raw) PaddingValues(0.dp) else PaddingValues(horizontal = 14.dp,vertical = 8.dp)) {
            if (fallback) item {
                Text(s(R.string.service_journal_format_limit),Modifier.padding(12.dp),style = Body,color = Muted)
            }
            if (raw && snapshotOnly) items(chunks) { chunk ->
                // The generic raw renderer is selectable. A manager preview has no copy or export.
                Text(readableOutput(chunk),Modifier.padding(horizontal = 12.dp),style = Mono,color = Ink)
            } else if (raw) outputBlocks(chunks)
            else items(rows.orEmpty()) { row -> JournalEntry(row,day) }
            if (state.value != null && count == 0) item {
                val hint = when {
                    matching == null -> R.string.execution_filtering
                    formatted && sample != null && rows == null -> R.string.service_journal_formatting
                    else -> R.string.service_empty_journal
                }
                Text(s(hint),Modifier.padding(12.dp),style = Body,color = Muted)
            }
        }
    }
}

@Composable
private fun JournalViewMenu(formatted: Boolean, select: (Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilledTonalButton(onClick = { open = true },modifier = Modifier.heightIn(min = 48.dp),
            contentPadding = PaddingValues(horizontal = 12.dp,vertical = 6.dp),
            colors = ButtonDefaults.filledTonalButtonColors(containerColor = Secondary,contentColor = Ink)) {
            Text(s(if (formatted) R.string.service_journal_formatted else R.string.service_journal_raw),style = Label)
            Spacer(Modifier.width(8.dp))
            Glyph(R.drawable.ic_chevron_down,Dim,16)
        }
        DropdownMenu(open,{ open = false }) {
            DropdownMenuItem(text = { Text(s(R.string.service_journal_formatted)) },
                onClick = { open = false; select(true) })
            DropdownMenuItem(text = { Text(s(R.string.service_journal_raw)) },
                onClick = { open = false; select(false) })
        }
    }
}

@Composable
private fun JournalEntry(row: SystemdJournalLine, day: DateTimeFormatter) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp),verticalArrangement = Arrangement.spacedBy(4.dp)) {
        row.date?.let { Text(day.format(it),Modifier.semantics { heading() },style = Label,color = Ink) }
        val time = row.time
        val source = row.source
        if (time != null && source != null) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(time,style = Small,color = Muted)
                Spacer(Modifier.weight(1f))
                Text(source,style = Small,color = Muted)
            }
        }
        Text(readableOutput(row.text),style = if (time == null) Mono else Body,color = Ink)
    }
    Spacer(Modifier.fillMaxWidth().height(1.dp).background(DividerColor))
}
