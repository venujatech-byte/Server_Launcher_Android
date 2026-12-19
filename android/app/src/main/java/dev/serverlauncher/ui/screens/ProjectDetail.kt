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
    var editLinks by remember(a.workspace, server, a.covered) { mutableStateOf(false) }
    val record = projectRecord(a, server, refresh)
    val unit = projectUnit(record?.id)
    val session = a.verifiedSession
    val dockerize = projectDockerRecipe(a,server,session)
    val recipe = dockerize?.draft
    if (dockerize != null && recipe != null) {
        Dockerize(a,server.name,recipe,dockerize.close)
        return
    }
    var buildInputs by remember(session, server, a.covered) { mutableStateOf(false) }
    val buildInputsAvailable = session != null && !a.preview && !a.covered && !local &&
        server.cwd.isNotBlank() && server.cwd != "." && a.servers.firstOrNull { it.port == server.port } == server
    if (buildInputs && buildInputsAvailable) {
        ProjectDockerInputs(a, server) { buildInputs = false }
        return
    }
    var snapshot by remember(session, server) { mutableStateOf(false) }
    if (snapshot && session != null) {
        ProjectPreview(a, subtitle, server) { snapshot = false }
        return
    }
    var observeStart by remember(session, server) { mutableStateOf(false) }
    var window by remember(session, server) { mutableStateOf<ListenerWindow?>(null) }
    if (editLinks && record?.id != null && record.book != null && !a.covered) {
        ProjectLinksEditor(a, server, record, subtitle, close = { saved ->
            editLinks = false
            if (saved) refresh++
        })
        return
    }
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
    val commands = projectLiveCommands(a,server,subtitle) { refresh++ }
    if (commands?.showing == true) return
    fun runAction(item: Snippet) {
        if (local) review = snippetRequest(a, item, ActivityKind.Command)
        else commands?.review?.invoke(item)
    }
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
        SegmentedTabs(listOf(s(R.string.project_overview),s(R.string.console_title),s(R.string.project_actions)),tab) {
            if (it != 0) window = null
            tab = it
        }
        Spacer(Modifier.height(14.dp))
        if (tab == 2) {
            ProjectActions(a, server, record, refresh, canRun, { settings = true }, { editLinks = true },
                { book, item -> draft = book to item }, ::runAction, ::manage, {})
        } else if (tab == 1 && !local && unit != null) {
            ServiceJournal(a,true,unit,refresh)
        } else Column(Modifier.verticalScroll(rememberScrollState())) {
            when (tab) {
                0 -> if (record == null) Text(s(R.string.project_checking), style = Body, color = Muted)
                    else {
                        if (record.failed) WorkspaceNotice(s(R.string.project_options), s(R.string.project_options_read_failed), true)
                        val openBuildInputs: (() -> Unit)? = if (buildInputsAvailable) ({ buildInputs = true }) else null
                        ProjectInfo(a,server,local,service,refresh,samples,window,dockerize?.open,openBuildInputs) { snapshot = true }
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
