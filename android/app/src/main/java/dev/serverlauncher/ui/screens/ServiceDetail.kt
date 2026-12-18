package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.*

@Composable
internal fun UnitDetail(a: Actions, target: String, user: Boolean, unit: String, back: () -> Unit) {
    var tab by rememberSaveable(user,unit) { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var review by remember { mutableStateOf<WorkRequest?>(null) }
    var output by remember { mutableStateOf<ExecutionOutput?>(null) }
    val result = output
    if (result != null) {
        ExecutionResult(target,result) { output = null; refresh++ }
        return
    }
    val pending = review
    if (pending != null) {
        WorkReview(a,target,pending) { output = it; review = null }
        return
    }
    var leaving by remember { mutableStateOf(false) }
    fun close() { leaving = true; back() }
    BackHandler(onBack = ::close)
    val view = UnitView.entries[tab]
    val scope = s(if (user) R.string.service_user else R.string.service_system)
    val owner = a.verifiedSession
    val latest by rememberUpdatedState(a)
    val revision = refresh
    val state = if (view == UnitView.STATUS || view == UnitView.FILES)
        remoteRead(a,Triple(user,unit,view),revision) { it.unitDetails(user,unit,view) } else null
    val fields = remember(state?.value) { serviceFields(state?.value.orEmpty()) }
    val canonical = view == UnitView.STATUS && fields["Id"] == unit && fields["LoadState"] == "loaded"
    fun request(action: UnitAction) {
        if (review != null || leaving || !canonical || tab != UnitView.STATUS.ordinal || refresh != revision ||
            owner == null || latest.covered || latest.verifiedSession !== owner) return
        review = remoteRequest(latest,ActivityKind.Service,R.string.execution_unit_warning) {
            it.prepareUnit(user,unit,action)
        }
    }
    ScreenScaffold(unit,"$target · $scope",::close,scroll = false,actions = {
        if (canonical) {
            when (fields["ActiveState"]) {
                "active" -> BottomActions(s(R.string.service_restart),{ request(UnitAction.RESTART) },
                    s(R.string.service_stop),{ request(UnitAction.STOP) },icon = R.drawable.ic_refresh_cw)
                "inactive", "failed" -> BottomActions(s(R.string.service_start),{ request(UnitAction.START) },
                    icon = R.drawable.ic_play)
                else -> Unit
            }
        }
    },trailing = {
        IconButton({ refresh++ }) { Glyph(R.drawable.ic_refresh_cw,description = s(R.string.refresh)) }
    }) {
        SegmentedTabs(listOf(s(R.string.service_status),s(R.string.service_files),
            s(R.string.service_links),s(R.string.service_journal)),tab) { tab = it }
        Spacer(Modifier.height(10.dp))
        when (view) {
            UnitView.JOURNAL -> ServiceJournal(a,user,unit,revision,systemd = true)
            UnitView.DEPENDENCIES -> UnitLinks(a,user,unit,revision) {
                !leaving && tab == UnitView.DEPENDENCIES.ordinal && refresh == revision
            }
            UnitView.STATUS, UnitView.FILES -> if (state != null) LazyColumn(Modifier.fillMaxSize()) {
                item {
                    RemoteReadStatus(a,state)
                    if (state.value != null) {
                        if (view == UnitView.STATUS) UnitStatus(unit,user,canonical,fields,::request)
                        else UnitFiles(fields)
                    }
                }
            } else Unit
        }
    }
}

@Composable
private fun UnitStatus(unit: String, user: Boolean, canonical: Boolean, fields: Map<String,String>,
                       request: (UnitAction) -> Unit) {
    val active = fields["ActiveState"].orEmpty()
    val fileState = fields["UnitFileState"].orEmpty()
    val tone = serviceTone(active)
    Card {
        ListRow(R.drawable.ic_settings,unit,fields["Description"].orEmpty(),tone) {
            StatusChip(active.ifEmpty { "–" },tone)
        }
    }
    Spacer(Modifier.height(12.dp))
    val stats = listOf(
        s(R.string.service_cpu_time) to serviceCpu(fields["CPUUsageNSec"]),
        s(R.string.memory) to serviceMemory(fields["MemoryCurrent"]),
        s(R.string.service_pid) to fields["MainPID"]?.toULongOrNull()?.takeUnless { it == 0uL }?.toString(),
    )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth < 300.dp * LocalDensity.current.fontScale) 1 else 3
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            stats.chunked(columns).forEach { group ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    group.forEach { (label,value) -> StatTile(label,value ?: "–",Modifier.weight(1f)) }
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    KeyValueCard(s(R.string.service_status) to fields["SubState"].orEmpty().ifEmpty { "–" },
        s(R.string.service_load) to (fields["LoadState"] ?: "–"),
        s(R.string.service_startup) to fileState.ifEmpty { "–" },
        s(R.string.service_entered) to (fields["ActiveEnterTimestamp"] ?: "–"),
        s(R.string.service_restarts) to (fields["NRestarts"] ?: "–"),
        s(R.string.service_result) to (fields["Result"] ?: "–"))
    Spacer(Modifier.height(12.dp))
    if (!canonical) WorkspaceNotice(s(R.string.service_unavailable),s(R.string.service_mismatch),true)
    else if (fileState == "enabled" || fileState == "disabled") Rows {
        ToggleRow(R.drawable.ic_power,s(if (user) R.string.service_user_startup else R.string.service_boot),
            s(R.string.service_startup_hint),fileState == "enabled") {
            request(if (it) UnitAction.ENABLE else UnitAction.DISABLE)
        }
    }
}

@Composable
private fun UnitFiles(fields: Map<String,String>) {
    SectionHeader(s(R.string.service_paths))
    val reported = listOf("FragmentPath" to R.string.service_fragment_path,"SourcePath" to R.string.service_source_path,
        "DropInPaths" to R.string.service_drop_ins)
    val paths = reported.mapNotNull { (key,label) -> fields[key]?.let { s(label) to it } }
    if (paths.isEmpty()) Text(s(R.string.service_no_paths),style = Body,color = Muted)
    else KeyValueCard(*paths.toTypedArray())
    Spacer(Modifier.height(12.dp))
    WorkspaceNotice(s(R.string.service_path_preview),s(R.string.service_path_hint))
}
