package dev.serverlauncher.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.server_launcher_core.*

@Composable
internal fun ProjectDetail(a: Actions, subtitle: String, server: SavedServer, back: () -> Unit, edit: () -> Unit) {
    var tab by rememberSaveable(a.workspace, server.port.toInt()) { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var review by remember { mutableStateOf<WorkRequest?>(null) }
    var output by remember { mutableStateOf<ExecutionOutput?>(null) }
    var draft by remember(a.workspace, server) { mutableStateOf<Pair<SnippetBook, Snippet>?>(null) }
    val local = a.deviceWorkspace
    val id by produceState<String?>(null, a.workspace, server, refresh) {
        value = null
        if (!a.preview) try {
            value = withContext(Dispatchers.IO) { projectId(a.workspace, server.port) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            value = null
        }
    }
    val unit = projectUnit(id)
    output?.let { result ->
        ExecutionResult(subtitle, result) { output = null; refresh++ }
        return
    }
    review?.let { request ->
        WorkReview(a, subtitle, request) { result -> output = result; review = null }
        return
    }
    fun manage(action: UnitAction) {
        review = remoteRequest(a, ActivityKind.Project, R.string.execution_project_warning) { session ->
            if (action == UnitAction.START) session.prepareProject(server)
            else session.prepareProjectAction(server, action)
        }
    }
    val connected = a.verifiedSession != null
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
                unit != null -> BottomActions(s(R.string.project_start), { manage(UnitAction.START) }, icon = R.drawable.ic_play)
                else -> BottomActions(s(R.string.edit_server), edit, icon = R.drawable.ic_settings)
            }
        }
    }) {
        val selector: @Composable () -> Unit = {
            SegmentedTabs(listOf(s(R.string.project_overview), s(R.string.console_title), s(R.string.project_actions)), tab) { tab = it }
            Spacer(Modifier.height(14.dp))
        }
        if (tab == 2) {
            ProjectActions(a, server, if (local) null else unit, refresh, canRun,
                { book, item -> draft = book to item }, ::runAction, ::manage, selector)
        } else if (tab == 1 && !local && unit != null) {
            ServiceJournal(a, true, unit, refresh, selector)
        } else Column(Modifier.verticalScroll(rememberScrollState())) {
            selector()
            when (tab) {
                0 -> ProjectInfo(a, server, local, unit, refresh)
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

@Composable
private fun ProjectInfo(a: Actions, server: SavedServer, local: Boolean, unit: String?, refresh: Int) {
    val snapshot = projectStatus(a, refresh)
    Rows {
        ProjectRow(server, snapshot) { a.go(if (local) Page.Console else Page.Listeners) }
        FieldRow(s(R.string.relative_directory), server.cwd)
        FieldRow(s(R.string.command), server.command, last = true)
    }
    Spacer(Modifier.height(12.dp))
    Text(s(R.string.project_port_note), style = Body, color = Muted)
    Spacer(Modifier.height(14.dp))
    if (local) {
        if (snapshot.ports.portState(server.port.toInt()) == PortState.Listening) LocalPreview(server.port.toInt())
        WorkspaceNotice(s(R.string.termux), s(R.string.project_terminal_detail))
    } else if (unit == null) {
        WorkspaceNotice(s(R.string.project_managed), s(R.string.project_missing_id))
    } else {
        val state = remoteRead(a, unit, refresh) { it.unitDetails(true, unit, UnitView.STATUS) }
        val fields = serviceFields(state.value.orEmpty())
        val exact = fields["Id"] == unit && fields["LoadState"] == "loaded" &&
            fields["Description"] == "Server Launcher " + unit.removePrefix("server-launcher-").removeSuffix(".service")
        SectionHeader(s(R.string.project_managed))
        when {
            exact -> KeyValueCard(s(R.string.service_status) to (fields["ActiveState"] ?: "–"),
                s(R.string.service_pid) to (fields["MainPID"]?.takeUnless { it == "0" } ?: "–"),
                s(R.string.memory) to (serviceMemory(fields["MemoryCurrent"]) ?: "–"),
                s(R.string.service_entered) to (fields["ActiveEnterTimestamp"] ?: "–"))
            state.error != 0 || state.value == null -> RemoteReadStatus(a, state)
            else -> Text(s(R.string.project_unconfirmed), style = Body, color = Muted)
        }
        Spacer(Modifier.height(12.dp))
        Text(s(R.string.project_managed_detail), style = Body, color = Dim)
    }
}

@Composable
private fun LocalPreview(port: Int) {
    val context = LocalContext.current
    val url = "http://127.0.0.1:$port/"
    var show by remember { mutableStateOf(false) }
    Rows {
        ListRow(R.drawable.ic_external_link, s(R.string.project_local_browser), url, Tone.Good, { show = true })
    }
    Spacer(Modifier.height(12.dp))
    if (show) AlertDialog(onDismissRequest = { show = false }, containerColor = SurfaceColor,
        title = { Text(s(R.string.project_local_browser)) }, text = { Text(s(R.string.project_local_notice, url)) },
        dismissButton = { TextButton({ show = false }) { Text(s(R.string.cancel_run)) } },
        confirmButton = { TextButton({
            show = false
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
            try { context.startActivity(Intent.createChooser(intent, null)) }
            catch (_: ActivityNotFoundException) { Toast.makeText(context, R.string.project_no_browser, Toast.LENGTH_LONG).show() }
        }) { Text(s(R.string.open)) } })
}
