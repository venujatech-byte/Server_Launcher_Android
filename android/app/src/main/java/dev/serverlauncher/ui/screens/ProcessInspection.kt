package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.MonitorPage
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.PanelRow
import uniffi.server_launcher_core.Session

private enum class ProcessTab(val label: Int,val title: Int,val source: MonitorPage) {
    Overview(R.string.monitor_overview,R.string.monitor_process,MonitorPage.Process),
    Files(R.string.monitor_files,R.string.monitor_process_files,MonitorPage.Descriptors),
    Maps(R.string.monitor_maps,R.string.monitor_process_maps,MonitorPage.Maps),
    Details(R.string.monitor_process_details_tab,R.string.monitor_process_properties,MonitorPage.Process),
    Io(R.string.monitor_io,R.string.monitor_process_io_title,MonitorPage.Io),
}

private val processTabs = ProcessTab.entries.filterNot { it == ProcessTab.Io }

@Composable
internal fun ProcessInspection(
    a: Actions,target: String,session: Session,pid: String,startInIo: Boolean,
    active: Boolean,visit: Int,automatic: Boolean,current: () -> Boolean,back: () -> Unit,
) {
    var tab by remember { mutableStateOf(if (startInIo) ProcessTab.Io else ProcessTab.Overview) }
    var ioFromOverview by remember { mutableStateOf(false) }
    var sourceRevision by remember { mutableIntStateOf(0) }
    fun choose(next: ProcessTab) {
        if (current() && next != tab) {
            ioFromOverview = next == ProcessTab.Io && tab == ProcessTab.Overview
            if (next.source != tab.source) sourceRevision++
            tab = next
        }
    }
    fun close() {
        if (tab == ProcessTab.Io && ioFromOverview && current()) choose(ProcessTab.Overview) else back()
    }
    BackHandler(onBack = ::close)
    val shown = tab
    val revision = sourceRevision
    val ownsSource = { current() && sourceRevision == revision }
    // Overview and Details are two presentations of one status read. Other tabs
    // have distinct snapshots; disposal alone is not the late-result fence.
    val state = key(revision) {
        observeMonitor(false,session,shown.source,pid,active,visit,automatic,ownsSource)
    }
    val snapshot = state.snapshot.takeIf { active && ownsSource() }
    val rows = snapshot?.rows.orEmpty()
    val status = if (shown.source == MonitorPage.Process && rows.value("Pid") == pid) rows else emptyList()
    val descriptors = remember(shown,rows) {
        if (shown != ProcessTab.Files) emptyList() else rows.mapNotNull { row ->
            row.id.takeIf { id -> id.toUIntOrNull()?.toString() == id }
        }.distinct()
    }
    var descriptorSearch by remember(revision,visit) { mutableStateOf("") }
    val matching = remember(descriptors,descriptorSearch) {
        val query = descriptorSearch.trim()
        if (query.isEmpty()) descriptors else descriptors.filter { it.contains(query) }
    }
    ScreenScaffold(s(shown.title),target,::close,scroll = false,trailing = {
        IconButton(onClick = { if (ownsSource() && !state.busy) state.request() },
            enabled = active && !state.busy) {
            Glyph(R.drawable.ic_refresh_cw,Blue,description = s(R.string.refresh))
        }
    }) {
        SegmentedTabs(processTabs.map { s(it.label) },processTabs.indexOf(shown),
            if (active) { i -> choose(processTabs[i]) } else null)
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth(),color = Blue)
        key(shown) {
            LazyColumn(Modifier.fillMaxSize(),contentPadding = PaddingValues(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                item {
                    Text(when {
                        state.busy -> s(R.string.monitor_sampling)
                        state.updated.isNotEmpty() -> s(R.string.monitor_sample,state.updated)
                        else -> s(R.string.monitor_process_no_snapshot)
                    },style = Body,color = Muted)
                    // Do not describe a numeric PID as a durable process identity.
                    if (active && !automatic && !state.busy && snapshot == null && state.error == 0)
                        Text(s(R.string.monitor_process_refresh_pid),style = Body,color = Muted)
                    if (state.error != 0 || snapshot != null &&
                        (rows.isEmpty() && shown != ProcessTab.Files || shown.source == MonitorPage.Process && status.isEmpty()))
                        InfoBanner(Tone.Warn,s(R.string.monitor_empty),s(R.string.monitor_process_error),R.drawable.ic_info)
                }
                when (shown) {
                    ProcessTab.Overview, ProcessTab.Details -> {
                        item {
                            Card {
                                val name = status.value("Name") ?: s(R.string.monitor_process_unknown)
                                val identity = s(R.string.monitor_process_pid,pid)
                                val stateLabel = status.value("State")
                                ListRow(R.drawable.ic_box,name,
                                    if (stateLabel == null) identity else s(R.string.monitor_process_identity,identity,stateLabel),
                                    Tone.Info,wrapTitle = true)
                            }
                        }
                        if (shown == ProcessTab.Overview) {
                            if (status.isNotEmpty()) item { ProcessStats(status,
                                "VmRSS" to R.string.monitor_process_resident,"Threads" to R.string.monitor_process_threads") }
                            item {
                                Text(s(R.string.monitor_process_overview_limit),style = Body,color = Muted)
                                Rows {
                                    ListRow(R.drawable.ic_database,s(R.string.monitor_process_io_title),s(R.string.monitor_host_io),
                                        Tone.Info,onClick = if (active) { { choose(ProcessTab.Io) } } else null)
                                }
                            }
                        } else {
                            if (status.isNotEmpty()) item { ProcessFields(status,propertyFields) }
                            item { Text(s(R.string.monitor_process_properties_limit),style = Body,color = Muted) }
                        }
                    }
                    ProcessTab.Files -> {
                        item { Text(s(R.string.monitor_host_files),style = Body,color = Muted) }
                        if (snapshot != null) {
                            item {
                                if (descriptors.isNotEmpty()) SearchField(descriptorSearch,
                                    s(R.string.monitor_process_find_fd),{ descriptorSearch = it.take(10) })
                                SectionHeader(s(R.string.monitor_process_descriptors))
                                Text(s(R.string.monitor_count,matching.size,descriptors.size),style = Body,color = Muted)
                                if (matching.isEmpty()) Text(s(if (descriptors.isEmpty()) R.string.monitor_process_no_fds
                                    else R.string.monitor_no_matches),style = Body,color = Muted)
                            }
                            items(matching,key = { it }) { number ->
                                val label = when (number) {
                                    "0" -> R.string.monitor_process_input
                                    "1" -> R.string.monitor_process_output
                                    "2" -> R.string.monitor_process_stderr
                                    else -> R.string.monitor_process_descriptor
                                }
                                Card(radius = 16) {
                                    ListRow(R.drawable.ic_file_text,s(label),s(R.string.monitor_process_fd,number),Tone.Info)
                                }
                            }
                        }
                    }
                    ProcessTab.Maps -> {
                        item { Text(s(R.string.monitor_host_maps),style = Body,color = Muted) }
                        if (rows.isNotEmpty()) {
                            item { ProcessStats(rows,"Rss" to R.string.monitor_process_resident,
                                "Pss" to R.string.monitor_process_pss) }
                            item { ProcessFields(rows,memoryFields) }
                        }
                    }
                    ProcessTab.Io -> {
                        if (active && ownsSource()) item { ProcessIoRate(a,pid,ownsSource) }
                        item { Text(s(R.string.monitor_host_io),style = Body,color = Muted) }
                        if (rows.isNotEmpty()) item { ProcessFields(rows,ioFields) }
                    }
                }
            }
        }
    }
}

private fun List<PanelRow>.value(key: String): String? =
    firstOrNull { it.id == key }?.subtitle?.takeIf { it.isNotBlank() }?.take(512)

@Composable
private fun ProcessStats(rows: List<PanelRow>,vararg fields: Pair<String,Int>) {
    val values = fields.mapNotNull { (key,label) -> rows.value(key)?.let { label to it } }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= (236 * LocalDensity.current.fontScale).dp) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            values.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    for ((label,value) in group) StatTile(s(label),value,Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ProcessFields(rows: List<PanelRow>,fields: List<Pair<String,Int>>) {
    val values = fields.mapNotNull { (key,label) -> rows.value(key)?.let { s(label) to it } }
    if (values.isNotEmpty()) KeyValueCard(*values.toTypedArray())
}

private val propertyFields = listOf(
    "Pid" to R.string.monitor_pid,"PPid" to R.string.monitor_process_parent,
    "Uid" to R.string.monitor_process_uids,"Gid" to R.string.monitor_process_gids,
    "State" to R.string.monitor_status,"Threads" to R.string.monitor_process_threads,
    "VmSize" to R.string.monitor_process_virtual,"VmRSS" to R.string.monitor_process_resident,
    "VmSwap" to R.string.monitor_process_swap,
    "voluntary_ctxt_switches" to R.string.monitor_process_switch_voluntary,
    "nonvoluntary_ctxt_switches" to R.string.monitor_process_switch_involuntary,
)

private val memoryFields = listOf(
    "Pss_Anon" to R.string.monitor_process_pss_anon,"Pss_File" to R.string.monitor_process_pss_file,
    "Pss_Shmem" to R.string.monitor_process_pss_shared,
    "Shared_Clean" to R.string.monitor_process_shared_clean,"Shared_Dirty" to R.string.monitor_process_shared_dirty,
    "Private_Clean" to R.string.monitor_process_private_clean,"Private_Dirty" to R.string.monitor_process_private_dirty,
    "Anonymous" to R.string.monitor_process_anon,"Swap" to R.string.monitor_process_swap,
    "SwapPss" to R.string.monitor_process_swap_pss,
)

private val ioFields = listOf(
    "read_bytes" to R.string.monitor_process_storage_read,"write_bytes" to R.string.monitor_process_storage_write,
    "rchar" to R.string.monitor_process_read_total,"wchar" to R.string.monitor_process_write_total,
    "syscr" to R.string.monitor_process_read_calls,"syscw" to R.string.monitor_process_write_calls,
)
