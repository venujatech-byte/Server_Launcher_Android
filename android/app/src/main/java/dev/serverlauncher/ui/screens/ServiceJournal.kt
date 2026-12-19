package dev.serverlauncher.ui.screens

import android.widget.Toast

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.outputChunks
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.UnitView

internal class JournalFollow {
    var enabled by mutableStateOf(false)
    var seconds by mutableIntStateOf(5)
}

@Composable
internal fun JournalIntervalMenu(feed: JournalFollow) {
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

@Composable
internal fun JournalFollowSwitch(feed: JournalFollow, subtitle: String, modifier: Modifier = Modifier) {
    Row(modifier.clip(RoundedCornerShape(18.dp)).background(SurfaceColor)
        .toggleable(feed.enabled, role = Role.Switch) { feed.enabled = it }
        .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(s(R.string.service_follow), style = Label, color = Ink)
            Text(subtitle, style = Small, color = Dim)
        }
        SwitchIndicator(feed.enabled)
    }
}

@Composable
internal fun FollowJournalTail(list: LazyListState, feed: JournalFollow, matching: String?,
                              filterActive: Boolean, last: Int) {
    val follow = feed.enabled
    LaunchedEffect(matching, follow, last) {
        if (follow && !filterActive && last >= 0) list.scrollToItem(last)
    }
    LaunchedEffect(follow) {
        if (follow) list.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) feed.enabled = false
        }
    }
}

/** Read only on the visible screen. The user controls following and each export. */
@Composable
internal fun ServiceJournal(a: Actions, user: Boolean, unit: String, refresh: Int,
                            header: @Composable () -> Unit = {}, systemd: Boolean = false) {
    val feed = remember(unit, user) { JournalFollow() }
    val save = rememberTextExport("text/plain", "service-journal.txt")
    val state = remoteRead(a, user to unit, refresh, feed.enabled, feed.seconds) {
        it.unitDetails(user, unit, UnitView.JOURNAL)
    }
    if (!systemd) key(unit,user) { JournalOutput(a,state,feed,save,header) }
    else {
        val owner = a.verifiedSession
        val connection = a.connection
        val latest by rememberUpdatedState(a)
        val vault by VaultLease.owners.state.collectAsState()
        val view = LocalView.current
        val entry = LocalLifecycleOwner.current
        val nav = LocalPickerNavigation.current
        val context = LocalContext.current
        val ticket = vault.id
        key(unit,user,a.workspace,connection,owner,ticket,vault.phase,a.covered) {
            fun owns() = owner != null && VaultLease.current(ticket) && !latest.preview && !latest.covered &&
                latest.workspace == a.workspace && latest.connection === connection && latest.verifiedSession === owner &&
                view.isAttachedToWindow && entry.lifecycle.currentState == Lifecycle.State.RESUMED &&
                (nav == null || entry is NavBackStackEntry && nav.currentBackStackEntry === entry)
            val copy = UnitJournalCopy(::owns) { content ->
                if (owns()) {
                    val shown = readableOutput(content)
                    val success = shown.length <= JOURNAL_COPY_LIMIT && context.copySensitive(
                        context.getString(R.string.service_journal),shown)
                    Toast.makeText(context,if (success) R.string.service_journal_copied
                        else R.string.service_journal_not_copied,Toast.LENGTH_SHORT).show()
                }
            }
            JournalOutput(a,state,feed,save,header,copy)
        }
    }
}

private const val JOURNAL_COPY_LIMIT = 100_000
internal class UnitJournalCopy(val owns: () -> Boolean,val write: (String) -> Unit)
private class JournalDelivery(val text: String,val copy: Boolean)

@Composable
internal fun JournalOutput(a: Actions, state: RemoteRead<String>, feed: JournalFollow,
                           save: (String) -> Unit, header: @Composable () -> Unit = {},
                           copy: UnitJournalCopy? = null) {
    var query by remember { mutableStateOf("") }
    var export by remember { mutableStateOf<JournalDelivery?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { if (export?.copy == true) export = null }
    val window = LocalWindowInfo.current
    val text = state.value.orEmpty()
    val filter = query.trim()
    val matching = filteredText(text, filter)
    if (copy == null) {
        val chunks = remember(matching) { outputChunks(matching.orEmpty()) }
        val list = rememberLazyListState()
        FollowJournalTail(list,feed,matching,filter.isNotEmpty(),if (chunks.isEmpty()) -1 else chunks.size + 2)
        LazyColumn(Modifier.fillMaxSize(),state = list) {
            item {
                header()
                OutputSearch(query, s(R.string.service_search_journal)) { query = it }
                SectionHeader(s(R.string.service_journal_title))
                RemoteReadStatus(a, state)
            }
            stickyHeader {
                Row(Modifier.fillMaxWidth().background(Background).padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    JournalFollowSwitch(feed,s(R.string.service_follow_hint),Modifier.weight(1f))
                    JournalIntervalMenu(feed)
                    val enabled = !matching.isNullOrBlank()
                    IconButton({ matching?.let { export = JournalDelivery(it,false) } },enabled = enabled) {
                        Glyph(R.drawable.ic_file_text,if (enabled) Blue else Dim,20,s(R.string.service_save_journal))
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
    } else Column(Modifier.fillMaxSize(),verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SystemdJournal(a,state,feed,matching,filter.isNotEmpty(),query,{ query = it },Modifier.weight(1f))
        val sample = matching?.takeUnless { it.isBlank() }
        val canCopy = sample != null && sample.length <= JOURNAL_COPY_LIMIT && window.isWindowFocused && copy.owns()
        BottomActions(s(R.string.service_save_journal),{
            if (sample != null && export == null) export = JournalDelivery(sample,false)
        },s(R.string.copy),{
            if (sample != null && sample.length <= JOURNAL_COPY_LIMIT && export == null &&
                window.isWindowFocused && copy.owns()) export = JournalDelivery(sample,true)
        },icon = R.drawable.ic_file_text,secondaryIcon = R.drawable.ic_copy,enabled = sample != null,secondaryEnabled = canCopy)
    }
    export?.let { snapshot ->
        AlertDialog(onDismissRequest = { export = null },containerColor = SurfaceColor,
            title = { Text(s(if (snapshot.copy) R.string.service_copy_journal else R.string.service_save_journal)) },
            text = { Text(s(when {
                snapshot.copy -> R.string.service_journal_copy_original
                copy != null -> R.string.service_journal_save_original
                else -> R.string.service_journal_privacy
            })) },
            dismissButton = { TextButton({ export = null }) { Text(s(R.string.cancel_run)) } },
            confirmButton = {
                val dialog = LocalWindowInfo.current
                TextButton({
                    if (export === snapshot && (!snapshot.copy || dialog.isWindowFocused && copy?.owns() == true)) {
                        export = null
                        if (snapshot.copy) copy?.write?.invoke(snapshot.text) else save(snapshot.text)
                    }
                },enabled = !snapshot.copy || dialog.isWindowFocused && copy?.owns() == true) {
                    Text(s(if (snapshot.copy) R.string.copy else R.string.console_save))
                }
            })
    }
}
