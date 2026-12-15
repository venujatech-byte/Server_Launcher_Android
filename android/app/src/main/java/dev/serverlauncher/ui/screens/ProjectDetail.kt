package dev.serverlauncher.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.*

@Composable
internal fun ProjectDetail(a: Actions, subtitle: String, server: SavedServer, back: () -> Unit,
                           samples: Samples?, edit: () -> Unit) {
    var tab by rememberSaveable(a.workspace, server.port.toInt()) { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var review by remember { mutableStateOf<WorkRequest?>(null) }
    var output by remember { mutableStateOf<ExecutionOutput?>(null) }
    var draft by remember(a.workspace, server) { mutableStateOf<Pair<SnippetBook, Snippet>?>(null) }
    val local = a.deviceWorkspace
    var settings by remember(a.workspace, server) { mutableStateOf(false) }
    val record = projectRecord(a, server, refresh)
    val unit = projectUnit(record?.id)
    val session = a.verifiedSession
    var snapshot by remember(session, server) { mutableStateOf(false) }
    if (snapshot && session != null) {
        ProjectPreview(a, subtitle, server) { snapshot = false }
        return
    }
    var observeStart by remember(session, server) { mutableStateOf(false) }
    var window by remember(session, server) { mutableStateOf<ListenerWindow?>(null) }
    if (settings && record != null) {
        ProjectPreferences(a, server, record) { saved ->
            settings = false
            if (saved) refresh++
        }
        return
    }
    output?.let { result ->
        ExecutionResult(subtitle, result) {
            window = if (observeStart && result.outcome == ActivityResultCode.Success)
                ListenerWindow(server.port.toInt(), SystemClock.elapsedRealtime()) else null
            observeStart = false
            output = null
            refresh++
        }
        return
    }
    review?.let { request ->
        WorkReview(a, subtitle, request) { result ->
            if (result == null) observeStart = false
            output = result
            review = null
        }
        return
    }
    fun manage(action: UnitAction) {
        observeStart = action == UnitAction.START && record?.options?.observePort == true
        val policy = record?.options?.policy?.takeIf { action == UnitAction.START }
        val notice = if (policy == null) R.string.execution_project_warning else R.string.project_policy_warning
        review = remoteRequest(a, ActivityKind.Project, notice) { session ->
            when {
                action != UnitAction.START -> session.prepareProjectAction(server, action)
                record?.book == null || readNotebook(a.workspace, "projects") != record.book.original -> null
                policy == null -> session.prepareProject(server)
                else -> session.prepareProjectWithOptions(server, policy.restartOnFailure,
                    policy.delay.toUInt(), policy.stopTimeout.toUInt())
            }
        }
    }
    val connected = session != null
    val canRun = if (local) a.integration?.linked == true else connected
    fun runAction(item: Snippet) { review = snippetRequest(a, item, ActivityKind.Command) }
    draft?.let { (book, item) ->
        SnippetEditor(a, if (local) s(R.string.termux) else subtitle, book, "commands", false, item,
            0, canRun, { draft = book to it }, { saved ->
                draft = null
                if (saved) refresh++
            }, ::runAction, fixedFolder = true)
        return
    }
    val status = if (tab == 0 && !local && unit != null)
        remoteRead(a, unit, refresh) { it.unitDetails(true, unit, UnitView.STATUS) }
    else RemoteRead<String>()
    val service = remember(record?.id, status) { ProjectService(record?.id, status) }
    ScreenScaffold(server.name, subtitle, back, scroll = false, trailing = {
        Row {
            IconButton({ refresh++ }) { Glyph(R.drawable.ic_refresh_cw, description = s(R.string.refresh)) }
            IconButton(edit) { Glyph(R.drawable.ic_settings, description = s(R.string.edit_server)) }
        }
    }, actions = {
        if (tab == 0) {
            when {
                local -> BottomActions(s(R.string.review_command), { a.review(server.port.toInt()) }, icon = R.drawable.ic_play)
                !connected -> BottomActions(s(R.string.project_ssh_status), { a.go(Page.Overview) }, icon = R.drawable.ic_server)
                record == null -> Unit
                service.matches -> BottomActions(s(R.string.project_review_restart), { manage(UnitAction.RESTART) },
                    s(R.string.project_review_stop), { manage(UnitAction.STOP) })
                record.failed -> BottomActions(s(R.string.retry), { refresh++ })
                unit != null && status.error == 0 && status.value == null -> Unit
                unit != null && service.fields["LoadState"] == "loaded" -> Unit
                unit != null -> BottomActions(s(R.string.project_start), { manage(UnitAction.START) }, icon = R.drawable.ic_play)
                else -> BottomActions(s(R.string.edit_server), edit, icon = R.drawable.ic_settings)
            }
        }
    }) {
        val selector: @Composable () -> Unit = {
            SegmentedTabs(listOf(s(R.string.project_overview), s(R.string.console_title), s(R.string.project_actions)), tab) {
                if (it != 0) window = null
                tab = it
            }
            Spacer(Modifier.height(14.dp))
        }
        if (tab == 2) {
            ProjectActions(a, server, record, refresh, canRun, { settings = true },
                { book, item -> draft = book to item }, ::runAction, ::manage, selector)
        } else if (tab == 1 && !local && unit != null) {
            ServiceJournal(a, true, unit, refresh, selector)
        } else Column(Modifier.verticalScroll(rememberScrollState())) {
            selector()
            when (tab) {
                0 -> if (record == null) Text(s(R.string.project_checking), style = Body, color = Muted)
                    else {
                        if (record.failed) WorkspaceNotice(s(R.string.project_options), s(R.string.project_options_read_failed), true)
                        ProjectInfo(a, server, local, service, refresh, samples, window) { snapshot = true }
                    }
                1 -> {
                    WorkspaceNotice(s(R.string.console_title), s(if (local) R.string.project_terminal_detail else R.string.project_missing_id))
                    Rows {
                        ListRow(R.drawable.ic_terminal, s(R.string.open_terminal), subtitle, onClick = { a.go(Page.Console) })
                        ListRow(R.drawable.ic_list_tree, s(R.string.logs), s(R.string.log_detail), Tone.Aqua, { a.go(Page.Logs) })
                    }
                }
            }
        }
    }
}

private class ProjectService(id: String?, val state: RemoteRead<String>) {
    val unit = projectUnit(id)
    val fields = serviceFields(state.value.orEmpty())
    val matches = matchesProject(id, fields)
}

@Composable
private fun ProjectInfo(a: Actions, server: SavedServer, local: Boolean, service: ProjectService, refresh: Int,
                        samples: Samples?, window: ListenerWindow?, preview: () -> Unit) {
    val snapshot = projectStatus(a, refresh, samples, window)
    Rows {
        ProjectRow(server, snapshot) { a.go(if (local) Page.Console else Page.Listeners) }
        FieldRow(s(R.string.relative_directory), server.cwd)
        FieldRow(s(R.string.command), server.command, last = true)
    }
    Spacer(Modifier.height(12.dp))
    Text(s(R.string.project_port_note), style = Body, color = Muted)
    Spacer(Modifier.height(14.dp))
    if (local) {
        if (!a.preview && snapshot.ports.portState(server.port.toInt()) == PortState.Listening) LocalPreview(server.port.toInt())
        WorkspaceNotice(s(R.string.termux), s(R.string.project_terminal_detail))
    } else if (service.unit == null) {
        WorkspaceNotice(s(R.string.project_managed), s(R.string.project_missing_id))
    } else {
        val fields = service.fields
        val port = server.port.toInt()
        if (!a.preview && service.matches && fields["ActiveState"] == "active" &&
            port >= 1024 && snapshot.ports.portState(port) == PortState.Listening) {
            Rows {
                ListRow(R.drawable.ic_globe, s(R.string.project_http_preview),
                    s(R.string.project_http_target, port), onClick = preview)
            }
        }
        SectionHeader(s(R.string.project_managed))
        when {
            service.matches -> KeyValueCard(s(R.string.service_status) to (fields["ActiveState"] ?: "–"),
                s(R.string.service_pid) to (fields["MainPID"]?.takeUnless { it == "0" } ?: "–"),
                s(R.string.memory) to (serviceMemory(fields["MemoryCurrent"]) ?: "–"),
                s(R.string.service_cpu_time) to (serviceCpu(fields["CPUUsageNSec"]) ?: "–"),
                s(R.string.service_restarts) to (fields["NRestarts"] ?: "–"),
                s(R.string.service_entered) to (fields["ActiveEnterTimestamp"] ?: "–"))
            service.state.error != 0 || service.state.value == null -> RemoteReadStatus(a, service.state)
            fields["LoadState"] == "loaded" -> WorkspaceNotice(s(R.string.service_unavailable),
                s(R.string.project_unit_mismatch), true)
            else -> Text(s(R.string.project_unconfirmed), style = Body, color = Muted)
        }
        Spacer(Modifier.height(12.dp))
        Text(s(R.string.project_managed_detail), style = Body, color = Dim)
    }
}
