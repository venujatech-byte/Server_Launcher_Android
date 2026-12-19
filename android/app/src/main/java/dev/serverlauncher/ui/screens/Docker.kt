package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.LocalManagedSshConfigured
import dev.serverlauncher.ui.nav.LocalManagedSshPending
import dev.serverlauncher.ui.nav.LocalManagedSshRetry
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.PanelRow
import uniffi.server_launcher_core.Session

internal val EnginePage.title: Int get() = when (this) {
    EnginePage.Overview -> R.string.engine_overview
    EnginePage.Containers -> R.string.engine_containers
    EnginePage.Images -> R.string.engine_images
    EnginePage.Networks -> R.string.engine_networks
    EnginePage.Volumes -> R.string.engine_volumes
    EnginePage.Compose -> R.string.engine_compose
    EnginePage.ComposeProjectContainers -> R.string.engine_compose_selected
    EnginePage.Disk -> R.string.engine_storage
    EnginePage.Container -> R.string.engine_container
    EnginePage.Statistics -> R.string.engine_stats
    EnginePage.Logs -> R.string.engine_container_logs
    EnginePage.Image -> R.string.engine_image
    EnginePage.ImageMetadata -> R.string.engine_image_metadata
    EnginePage.Layers -> R.string.engine_layers
    EnginePage.History -> R.string.engine_history
    EnginePage.Network -> R.string.engine_network
    EnginePage.NetworkAttachments -> R.string.engine_network_attachments
    EnginePage.Volume -> R.string.engine_volume
    EnginePage.Services -> R.string.engine_services
    EnginePage.Dependencies -> R.string.engine_dependencies
    EnginePage.Mounts -> R.string.engine_mounts
}

private val EnginePage.icon: Int get() = when (this) {
    EnginePage.Containers -> R.drawable.ic_boxes
    EnginePage.Networks -> R.drawable.ic_network
    EnginePage.Volumes -> R.drawable.ic_folder
    EnginePage.Disk -> R.drawable.ic_database
    EnginePage.Compose -> R.drawable.ic_scroll_text
    else -> R.drawable.ic_box
}

@Composable
fun Docker(a: Actions, name: String) {
    val session = a.verifiedSession
    // Retain the Builds landing, not its receipts or draft, if this route disconnects.
    var builds by remember(a.workspace) { mutableStateOf(false) }
    key(a.workspace, session) { DockerWorkspace(a, name, session, builds) { builds = it } }
}

@Composable
private fun DockerWorkspace(a: Actions, name: String, session: Session?, builds: Boolean, showBuilds: (Boolean) -> Unit) {
    val online = session != null
    val path = remember { mutableStateListOf(EngineLocation()) }
    val current = path.last()
    val page = current.page
    var pageVisit by remember { mutableIntStateOf(0) }
    fun back() {
        pageVisit++
        if (path.size > 1) path.removeAt(path.lastIndex) else a.back()
    }
    fun visit(next: EngineLocation) { pageVisit++; path.add(next) }
    BackHandler(path.size > 1, ::back)
    if (page == EnginePage.ComposeProjectContainers) return DockerComposeContainers(a,current,::back)
    var recipe by remember { mutableStateOf(false) }
    if (recipe) return Dockerize(a, name) { recipe = false }
    val openRecipe: @Composable () -> Unit = {
        ListRow(R.drawable.ic_file_text, s(R.string.recipe_title), s(R.string.recipe_stack), Tone.Info, { recipe = true })
    }
    val openBuilds: @Composable () -> Unit = {
        ListRow(R.drawable.ic_boxes, s(R.string.engine_builds), s(R.string.engine_builds_recent),
            Tone.Info, { pageVisit++; showBuilds(true) })
    }
    var actions by remember { mutableStateOf(false) }
    val tracked = online && !a.covered && !a.preview
    val jobs = if (tracked) a.connection?.dockerJobs.orEmpty() else emptyList()
    var history by remember { mutableStateOf(false) }
    var buildForm by remember { mutableStateOf(false) }
    var imageForm by remember(current) { mutableStateOf(false) }
    var showing by remember { mutableStateOf<EngineJob?>(null) }
    LaunchedEffect(tracked) {
        if (!tracked) {
            buildForm = false
            imageForm = false
            showing = null
        }
    }
    fun openReceipt(receipt: EngineJob) {
        if (tracked && a.verifiedSession === session && a.connection?.dockerJobs.orEmpty().any { it === receipt }) {
            pageVisit++
            showing = receipt
        }
    }
    fun finishJob(operation: EngineChange, output: ExecutionOutput, approvedTag: String?) {
        actions = false
        buildForm = false
        imageForm = false
        val job = EngineJob(operation, System.currentTimeMillis(), output,
            reviewedBuildTag = approvedTag.takeIf { operation == EngineChange.Build },
            reviewedPullTag = approvedTag.takeIf { operation == EngineChange.Pull })
        if (a.connection?.updateDockerJobs(session, job) == true) openReceipt(job)
    }
    val receipt = showing?.takeIf { selected -> jobs.any { it === selected } }
    if (receipt != null) {
        val successfulTag = receipt.successfulBuildImageTag
        val tag = successfulTag ?: receipt.uncertainImageTag
        val visit = pageVisit
        val imageCheck: (@Composable () -> Unit)? = if (tag == null || session == null) null else {
            {
                key(visit) {
                    DockerImageTagCheck(tag, session, receipt.action == EngineChange.Pull, successfulTag != null) {
                        pageVisit == visit && !a.preview && !a.covered && a.verifiedSession === session &&
                            showing === receipt && a.connection?.dockerJobs.orEmpty().any { it === receipt }
                    }
                }
            }
        }
        return DockerJobDetails(name, receipt, reconciliation = imageCheck) { showing = null }
    }
    if (history) return DockerJobHistory(name, jobs, ::openReceipt,
        { if (tracked) a.connection?.updateDockerJobs(session, null) }) { history = false }
    if (buildForm && tracked) return DockerBuildForm(a, name, { buildForm = false }, ::finishJob)
    if (builds) return DockerBuilds(name, tracked, jobs, ::openReceipt, { history = true },
        { if (tracked && a.verifiedSession === session) buildForm = true }, { recipe = true },
        { showBuilds(false); a.go(Page.Servers) }, { showBuilds(false) })
    if (page == EnginePage.Disk) return DockerDiskUsage(a, name, ::back)
    if (imageForm && tracked) return DockerImageContainerForm(a, name, current, { imageForm = false }, ::finishJob)
    if (actions) return DockerActions(a, name, current, { actions = false },
        { actions = false; visit(it) }, ::finishJob)
    if (page == EnginePage.Logs) SecureWindow()
    key(current) {
        var refresh by remember { mutableIntStateOf(0) }
        var follow by remember { mutableStateOf(false) }
        var query by remember { mutableStateOf("") }
        var filtered by remember { mutableStateOf(false) }
        val logs = page == EnginePage.Logs
        var logFollow by remember(a.covered,a.preview) { mutableStateOf(ContainerLogFollow()) }
        if (logs) LifecycleEventEffect(Lifecycle.Event.ON_STOP) { logFollow = ContainerLogFollow() }
        val stats = if (page == EnginePage.Statistics) containerStats(a,current,session,refresh,follow) else null
        val reading = stats?.status ?: remoteRead(a,current,refresh,logs && logFollow.enabled,
            minimumState = if (page == EnginePage.Container) Lifecycle.State.RESUMED else Lifecycle.State.STARTED) {
            current.read(it)
        }
        // A completed periodic read (even an error) must not move or replace the paused view.
        val status = if (logs && logFollow.paused) RemoteRead(value = logFollow.shown(reading.value)) else reading
        val readRevision = refresh
        val activeVisit = pageVisit
        val snapshot = status.value
        val containerOverview = page == EnginePage.Container && tracked && snapshot != null
        val overviewUsage = if (containerOverview && hasRunningContainerDetail(snapshot)) {
            val statsTarget = remember(current) { current.copy(page = EnginePage.Statistics) }
            containerStats(a, statsTarget, session, refresh, follow = false).status
        } else null
        val statsIo = if (page == EnginePage.Statistics && snapshot != null)
            remember(snapshot) { ContainerIo.from(snapshot) } else null
        val rows = if (statsIo != null && snapshot != null) remember(snapshot) {
            snapshot.filterNot { it.id == "NetIO" || it.id == "BlockIO" }
        } else snapshot.orEmpty()
        val visible = remember(rows, query, filtered) {
            val matching = matchingRows(rows, query, page == EnginePage.Logs && filtered)
            if (page == EnginePage.Containers && filtered) matching.filter { it.state == "running" } else matching
        }
        val save = rememberTextExport("text/plain", "container-log.txt")
        val top = page == EnginePage.Overview
        ScreenScaffold(s(if (top) R.string.docker_title else page.title), current.label.ifEmpty { name },
            ::back, scroll = false, trailing = {
                if (online) Row {
                    if (page.changes().isNotEmpty()) IconButton({ actions = true }) {
                        Glyph(R.drawable.ic_ellipsis, description = s(R.string.engine_actions))
                    }
                    IconButton({
                        if (logs) logFollow = logFollow.refresh()
                        refresh++
                    }) { Glyph(R.drawable.ic_refresh_cw, description = s(R.string.engine_refresh)) }
                }
            }) {
            if (!online) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (!LocalManagedSshPending.current)
                        WorkspaceNotice(s(R.string.docker_title), s(R.string.engine_ssh_hint))
                    Rows { openRecipe(); openBuilds() }
                    val offlineAction = dockerOfflineAction(a.covered, a.preview, LocalManagedSshPending.current,
                        LocalManagedSshRetry.current, LocalManagedSshConfigured.current,
                        !a.deviceWorkspace && a.connection?.host?.config != null)
                    when (offlineAction) {
                        DockerOfflineAction.Reconnect -> VerifiedReconnect(a, R.string.engine_ssh_setup)
                        DockerOfflineAction.SshSetup -> TextButton({ a.go(Page.Overview) }) { Text(s(R.string.engine_ssh_setup)) }
                        DockerOfflineAction.ChooseWorkspace -> TextButton(a.panel) { Text(s(R.string.select_linux)) }
                        DockerOfflineAction.None -> Unit
                    }
                }
                return@ScreenScaffold
            }
            if (!top) {
                ProjectSearch(query, s(R.string.engine_filter)) { query = it }
                Spacer(Modifier.height(8.dp))
            }
            if (page == EnginePage.Logs || page == EnginePage.Containers) {
                val labels = if (page == EnginePage.Logs) listOf(s(R.string.engine_all), s(R.string.engine_stderr))
                else listOf(s(R.string.engine_all_containers), s(R.string.engine_active))
                SegmentedTabs(labels, if (filtered) 1 else 0) { filtered = it == 1 }
            }
            if (logs) {
                ContainerLogControls(logFollow.enabled,logFollow.paused) { on ->
                    logFollow = if (on) logFollow.resume() else logFollow.pause(status.value)
                    if (on && reading.error != 0) refresh++ // explicit resume also retries a failed snapshot
                }
                ContainerLogDelivery(a,session,current.id,visible,save) {
                    pageVisit == activeVisit && path.lastOrNull() === current && !recipe && !actions &&
                        !history && showing == null && !builds
                }
            }
            val readStatus: @Composable () -> Unit = {
                when (status.error) {
                    R.string.engine_docker_socket_denied, R.string.engine_docker_sudo_password_required ->
                        WorkspaceNotice(s(R.string.engine_socket_access),s(status.error),true)
                    else -> if (page == EnginePage.Statistics && status.error == R.string.remote_failed) {
                        WorkspaceNotice(s(R.string.engine_stats_unavailable), s(R.string.engine_stats_refresh), true)
                    } else if (page == EnginePage.ImageMetadata && status.error == R.string.remote_failed) {
                        WorkspaceNotice(s(R.string.engine_image_metadata_unavailable), s(R.string.engine_image_metadata_scope), true)
                    } else {
                        RemoteReadStatus(a,status)
                        if (status.error != 0) Text(s(R.string.engine_client),style = Body,color = Dim)
                    }
                }
            }
            val listContent: LazyListScope.(Boolean) -> Unit = { inlineLogs ->
                item {
                    if (top) {
                        readStatus()
                        DockerSudoReview(a,session,status.error,readRevision,ownsRead = {
                            refresh == readRevision && pageVisit == activeVisit && path.lastOrNull() === current &&
                                !recipe && !actions && !history && showing == null
                        }) { refresh++ }
                        Rows {
                            openRecipe()
                            openBuilds()
                            ListRow(R.drawable.ic_list_tree, s(R.string.engine_jobs), s(R.string.engine_job_scope),
                                Tone.Violet, { history = true }) { StatusChip(jobs.size.toString(), Tone.Violet, false) }
                        }
                        DockerReadiness(a)
                        SectionHeader(s(R.string.engine_inventory), s(R.string.engine_actions)) { actions = true }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            engineLists.chunked(3).forEach { group ->
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    for (category in group) QuickTile(category.icon, s(category.title), Blue,
                                        Modifier.weight(1f)) { visit(EngineLocation(category)) }
                                }
                            }
                        }
                        SectionHeader(s(R.string.engine_overview))
                        Text(s(R.string.engine_socket), style = Mono, color = Dim)
                    }
                    if (current.id.isNotEmpty()) {
                        SectionHeader(s(R.string.engine_full_id))
                        SelectionContainer { Text(readableOutput(current.id), color = Dim, style = Mono) }
                        Spacer(Modifier.height(8.dp))
                    }
                    if (containerOverview) ContainerOverviewUsageCard(overviewUsage)
                    if (page == EnginePage.Image || page == EnginePage.Container) {
                        val details = if (page == EnginePage.Image) listOf(EnginePage.Layers, EnginePage.History)
                            else listOf(EnginePage.Statistics, EnginePage.Logs)
                        Rows {
                            for (target in details) ListRow(target.icon, s(target.title), current.label,
                                onClick = { visit(current.copy(page = target)) })
                            if (tracked && status.error == 0 && status.value != null && current.canCreateFromImage())
                                ListRow(R.drawable.ic_box, s(R.string.engine_create_from_image),
                                    s(R.string.engine_create_from_image_hint), onClick = {
                                        if (a.verifiedSession === session && path.lastOrNull() === current) imageForm = true
                                    })
                        }
                    }
                    current.imageMetadata()?.let { target ->
                        Rows {
                            ListRow(target.page.icon,s(target.page.title),s(R.string.engine_image_metadata_short),
                                onClick = { visit(target) })
                        }
                    }
                    if (page == EnginePage.ImageMetadata) Text(s(R.string.engine_image_metadata_scope),style = Body,color = Dim)
                    current.attachments()?.let { target ->
                        Rows { ListRow(R.drawable.ic_network,s(R.string.engine_view_attachments),
                            s(R.string.engine_attachments_scope),onClick = { visit(target) }) }
                    }
                    if (page == EnginePage.Statistics) {
                        Rows { ToggleRow(R.drawable.ic_refresh_cw,
                            s(R.string.engine_follow_stats),s(R.string.engine_follow_stats_hint),follow) {
                            if (!it) stats?.trend?.clear()
                            follow = it
                        } }
                        if (snapshot != null) {
                            stats?.trend?.let { ContainerTrendCard(it) }
                            statsIo?.let { ContainerIoCard(it) }
                        }
                    }
                    if (page == EnginePage.Logs) {
                        Text(s(R.string.engine_log_scope), Modifier.padding(vertical = 8.dp), style = Body, color = Dim)
                        if (visible.isNotEmpty()) SectionHeader(s(R.string.logs))
                    }
                    if (page == EnginePage.NetworkAttachments) {
                        Text(s(R.string.engine_attachments_scope),style = Body,color = Dim)
                        if (status.error == 0) RemoteReadStatus(a,status)
                        else WorkspaceNotice(s(R.string.engine_attachments_unavailable),s(status.error),true)
                    } else if (!top) {
                        readStatus()
                    }
                    if (status.value != null) {
                        SectionHeader(if (page == EnginePage.Containers && query.isEmpty() && !filtered)
                            s(R.string.engine_running, rows.count { it.state == "running" }, rows.size)
                        else s(R.string.engine_summary, visible.size, rows.size))
                        if (visible.isEmpty()) Text(s(if (page == EnginePage.NetworkAttachments && rows.isEmpty())
                            R.string.engine_attachments_empty else R.string.engine_empty),style = Body,color = Dim)
                    }
                }
                itemsIndexed(visible) { _, row ->
                    key(row) {
                        val child = current.child(row)
                        if (page == EnginePage.Logs) ContainerLine(row,inlineLogs)
                        else EngineRow(page, row, child?.let { { visit(it) } })
                    }
                }
            }
            val listState = rememberLazyListState()
            if (logs) LaunchedEffect(logFollow.enabled,visible,listState) {
                if (logFollow.enabled && visible.isNotEmpty()) {
                    // The list has one header item. Only the latest matching row is a target.
                    listState.scrollToItem(visible.size)
                }
            }
            val list: @Composable (Boolean) -> Unit = { inlineLogs ->
                LazyColumn(Modifier.fillMaxSize(),state = listState,verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(vertical = 8.dp)) { listContent(this,inlineLogs) }
            }
            if (logs) {
                val pause by rememberUpdatedState({ logFollow = logFollow.pause(status.value) })
                val gestures = remember {
                    object : NestedScrollConnection {
                        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                            // Scroll toward older rows; programmatic following must not pause itself.
                            if (source == NestedScrollSource.UserInput && available.y > 0f) pause()
                            return Offset.Zero
                        }
                    }
                }
                BoxWithConstraints(Modifier.fillMaxSize().nestedScroll(gestures)) {
                    // Leave space for the stream badge, a Docker timestamp and a useful message preview.
                    val inlineWidth = 560.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                    list(constraints.hasBoundedWidth && maxWidth >= inlineWidth)
                }
            } else list(false)
        }
    }
}

@Composable
internal fun EngineRow(page: EnginePage, row: PanelRow, select: (() -> Unit)?) {
    val tone = when (row.state) {
        "running" -> Tone.Good
        "exited", "dead" -> Tone.Warn
        else -> Tone.Info
    }
    Card(modifier = Modifier.tap(select), radius = 14) {
        Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(readableOutput(row.title), Modifier.weight(1f), color = Ink, style = Label)
                if (select != null) Glyph(R.drawable.ic_chevron_right, Dim)
            }
            val labelMatch = page == EnginePage.ComposeProjectContainers
            if (!labelMatch && row.subtitle.isNotBlank()) Text(readableOutput(row.subtitle), color = Muted, style = Mono)
            if (!labelMatch && row.detail.isNotBlank()) Text(readableOutput(row.detail), color = Dim, style = Body)
            if (labelMatch || page == EnginePage.NetworkAttachments) SelectionContainer {
                Text(readableOutput(row.id),color = Dim,style = Mono)
            }
            if (row.state.isNotBlank()) StatusChip(readableOutput(row.state), tone)
        }
    }
}

@Composable
private fun ContainerLogControls(follow: Boolean, paused: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(follow,role = Role.Switch,onValueChange = change),
        horizontalArrangement = Arrangement.spacedBy(8.dp),verticalAlignment = Alignment.CenterVertically) {
        Text(s(R.string.engine_log_auto_refresh),Modifier.weight(1f),style = Small,color = Ink)
        SwitchIndicator(follow)
    }
    if (follow || paused) Text(s(if (follow) R.string.engine_log_follow_hint else R.string.engine_log_follow_paused),
        style = Small,color = Muted)
}

@Composable
private fun ContainerLine(row: PanelRow, inlineLogs: Boolean) {
    var open by remember(row) { mutableStateOf(false) }
    val hint = s(if (open) R.string.engine_hide else R.string.engine_expand)
    val line = readableOutput(row.title)
    val alignInline = inlineLogs && !open && row.subtitle.length <= 32 && row.subtitle.all { it in ' '..'~' }
    Card(Modifier.semantics { stateDescription = hint }.tap { open = !open }, color = Inset, radius = 12) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusChip(row.state, if (row.state == "stderr") Tone.Warn else Tone.Info, false)
                if (alignInline) {
                    if (row.subtitle.isNotEmpty()) Text(row.subtitle,color = Dim,style = Mono,maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Text(line,Modifier.weight(1f),color = Muted,style = Mono,maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                } else Text(row.subtitle, Modifier.weight(1f), color = Dim, style = Mono)
                Glyph(if (open) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right, Dim, 16)
            }
            if (open) SelectionContainer { Text(line, color = Ink, style = Mono) }
            else if (!alignInline) Text(line, color = Muted, style = Mono, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
