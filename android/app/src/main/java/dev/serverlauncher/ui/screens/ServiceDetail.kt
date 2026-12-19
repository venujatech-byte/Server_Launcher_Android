package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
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

private class UnitReview(
    val request: WorkRequest, val requireFocus: Boolean = false, val discardUnused: (() -> Unit)? = null,
)

@Composable
internal fun UnitDetail(a: Actions, target: String, user: Boolean, unit: String, back: () -> Unit) {
    var tab by rememberSaveable(user,unit) { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var review by remember(a.workspace,user,unit) { mutableStateOf<UnitReview?>(null) }
    var output by remember(a.workspace,user,unit) { mutableStateOf<ExecutionOutput?>(null) }
    val scope = s(if (user) R.string.service_user else R.string.service_system)
    val destination = "$target · $scope"
    val result = output
    if (result != null) {
        val backToStatus = { output = null; refresh++; Unit }
        val reloadApproval = result.systemReloadApproval
        val serviceApproval = result.systemServiceApproval
        when {
            !user && reloadApproval != null ->
                SystemdReloadOutput(a,destination,result,reloadApproval,backToStatus) { next ->
                    output = null
                    review = UnitReview(next.request,requireFocus = true,discardUnused = next::discardUnused)
                }
            !user && serviceApproval != null ->
                SystemdServiceDenied(a,destination,unit,result,serviceApproval,backToStatus) { next ->
                    output = null
                    review = UnitReview(next.request,requireFocus = true,discardUnused = next::discardUnused)
                }
            else -> ExecutionResult(destination,result,backToStatus)
        }
        return
    }
    val pending = review
    if (pending != null) {
        DisposableEffect(pending) { onDispose { pending.discardUnused?.invoke() } }
        WorkReview(a,destination,pending.request,requireWindowFocus = pending.requireFocus) {
            output = it
            review = null
        }
        return
    }
    var leaving by remember { mutableStateOf(false) }
    fun close() { leaving = true; back() }
    BackHandler(onBack = ::close)
    var filesVisit by remember(user,unit) { mutableStateOf(Any()) }
    val view = UnitView.entries[tab]
    val owner = a.verifiedSession
    val latest by rememberUpdatedState(a)
    val revision = refresh
    val state = if (view == UnitView.STATUS || view == UnitView.FILES)
        remoteRead(a,Triple(user,unit,view),revision) { it.unitDetails(user,unit,view) } else null
    val fields = remember(state?.value) { serviceFields(state?.value.orEmpty()) }
    val canonical = view == UnitView.STATUS && fields["Id"] == unit && fields["LoadState"] == "loaded"
    val startup = if (canonical && !unit.endsWith("@.service")) when (fields["UnitFileState"]) {
        "enabled" -> UnitAction.DISABLE
        "disabled" -> UnitAction.ENABLE
        else -> null
    } else null
    fun ownsStatus() = !leaving && tab == UnitView.STATUS.ordinal && refresh == revision &&
        owner != null && latest.workspace == a.workspace && !latest.preview && !latest.covered &&
        latest.verifiedSession === owner
    fun request(action: UnitAction) {
        if (review != null || !canonical || !ownsStatus()) return
        val changingStartup = action == UnitAction.ENABLE || action == UnitAction.DISABLE
        if (changingStartup && action != startup) return
        val notice = if (changingStartup) R.string.service_startup_review else R.string.execution_unit_warning
        val scoped = !user && (action == UnitAction.STOP || action == UnitAction.RESTART)
        val request = if (scoped) systemServiceRequest(latest,unit,action,notice) ?: return
        else remoteRequest(latest,ActivityKind.Service,notice) { it.prepareUnit(user,unit,action) }
        review = UnitReview(request,requireFocus = scoped)
    }
    fun reloadManager() {
        if (review != null || !ownsStatus()) return
        val notice = if (user) R.string.service_reload_review_user else R.string.service_reload_review_system
        val request = if (user) remoteRequest(latest,ActivityKind.Service,notice) {
            it.prepareUnitManagerReload(true)
        } else systemManagerReloadRequest(latest,notice) ?: return
        review = UnitReview(request,requireFocus = true)
    }
    ScreenScaffold(unit,destination,::close,scroll = false,actions = {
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
            s(R.string.service_links),s(R.string.service_journal)),tab) {
                if (tab != it) filesVisit = Any()
                tab = it
            }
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
                        if (view == UnitView.STATUS) {
                            UnitStatus(unit,user,scope,canonical,startup,fields,::request,
                                if (owner != null && !a.preview && !a.covered) ::reloadManager else null)
                            if (!user && canonical && fields["Transient"] == "no") {
                                Spacer(Modifier.height(10.dp))
                                UnitStartupLinks(a,unit,revision,::ownsStatus)
                            }
                        } else {
                            val visit = filesVisit
                            val path = fields["FragmentPath"]
                            fun currentFiles() = !leaving && tab == UnitView.FILES.ordinal &&
                                filesVisit === visit && refresh == revision
                            UnitFiles(fields)
                            UnitMainFilePreview(a,user,unit,path,visit,revision,::currentFiles)
                            UnitDropInFiles(a,user,unit,visit,revision,::currentFiles)
                            UnitContainingFolder(a,user,unit,path,visit,revision,::currentFiles)
                        }
                    }
                }
            } else Unit
        }
    }
}

@Composable
private fun UnitStatus(unit: String, user: Boolean, scope: String, canonical: Boolean, startup: UnitAction?,
                       fields: Map<String,String>, request: (UnitAction) -> Unit, reloadManager: (() -> Unit)?) {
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
    else Card {
        val title = s(if (user) R.string.service_user_startup else R.string.service_boot)
        if (startup != null) {
            val label = if (startup == UnitAction.ENABLE) R.string.service_startup_enable
                else R.string.service_startup_disable
            ListRow(R.drawable.ic_power,title,s(R.string.service_startup_hint),wrapTitle = true) {
                FilledTonalButton(onClick = { request(startup) },modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp,vertical = 6.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = Tone.Info.bg,contentColor = Tone.Info.fg)) {
                    Text(s(label),style = Label)
                }
            }
        } else ListRow(R.drawable.ic_power,title,s(R.string.service_startup_unavailable),wrapTitle = true)
    }
    Spacer(Modifier.height(10.dp))
    Card {
        ListRow(R.drawable.ic_refresh_cw,s(R.string.service_reload_manager),
            s(R.string.service_reload_manager_hint,scope),
            tone = if (reloadManager == null) Tone.Quiet else Tone.Info,
            onClick = reloadManager)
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
}
