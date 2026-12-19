package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*

@Composable
internal fun DockerActions(
    a: Actions, name: String, current: EngineLocation, back: () -> Unit,
    inspect: (EngineLocation) -> Unit, finished: (EngineChange, ExecutionOutput, String?) -> Unit
) {
    var choice by remember { mutableStateOf<EngineChange?>(null) }
    val action = choice
    if (action == null) {
        BackHandler { back() }
        return ScreenScaffold(s(R.string.engine_actions), current.label.ifBlank { name }, back) {
            Rows {
                current.page.changes().forEach { item ->
                    val danger = item.destructive
                    ListRow(if (danger) R.drawable.ic_triangle_alert else R.drawable.ic_box, s(item.label),
                        name, if (danger) Tone.Danger else Tone.Info, { choice = item })
                }
            }
            Spacer(Modifier.height(12.dp))
            WorkspaceNotice(s(R.string.engine_socket), s(R.string.engine_review_target))
        }
    }
    DockerForm(a, name, current, action, { choice = null }, inspect, finished)
}

@Composable
internal fun DockerBuildForm(
    a: Actions, name: String, back: () -> Unit, finished: (EngineChange, ExecutionOutput, String?) -> Unit,
) = DockerForm(a, name, EngineLocation(), EngineChange.Build, back, {}, finished)

@Composable
internal fun DockerImageContainerForm(
    a: Actions, name: String, current: EngineLocation, back: () -> Unit,
    finished: (EngineChange, ExecutionOutput, String?) -> Unit,
) = DockerForm(a, name, current, EngineChange.NewContainerFromImage, back, {}, finished)

private fun selectedImageCreate(a: Actions, form: EngineInput): WorkRequest? {
    val owner = a.verifiedSession ?: return null
    val workspace = a.workspace
    val ticket = VaultLease.owners.state.value.id
    return WorkRequest(workspace, ActivityKind.Docker, form.operation.note, {
        !it.preview && !it.covered && !it.deviceWorkspace && it.verifiedSession === owner &&
            it.workspace == workspace && VaultLease.current(ticket)
    }) {
        val task = form.prepare(owner) ?: return@WorkRequest null
        try {
            PreparedWork(task.preview(), task::close) {
                val wire = task.run()
                val confirmed = confirmedContainerCreate(wire.stdout, wire.stderr, wire.exitCode.toLong(), wire.truncated)
                ExecutionOutput(wire.stdout, wire.stderr, if (confirmed) 0L else null, wire.truncated)
            }
        } catch (failure: Exception) {
            task.close()
            throw failure
        }
    }
}

@Composable
private fun DockerForm(
    a: Actions, name: String, current: EngineLocation, action: EngineChange, close: () -> Unit,
    inspect: (EngineLocation) -> Unit, finished: (EngineChange, ExecutionOutput, String?) -> Unit
) {
    var draft by remember { mutableStateOf(EngineInput(action, current)) }
    var confirm by remember { mutableStateOf(false) }
    var trusted by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf<Pair<WorkRequest, String?>?>(null) }
    var filesVisit by remember { mutableStateOf<DockerBuildInputVisit?>(null) }
    val filePreview = filesVisit
    if (filePreview != null) {
        return DockerInputsPreview(a, name, filePreview.folder, filePreview, { filesVisit = null },
            ownsInput = { next ->
                filesVisit === filePreview && filePreview.owns(draft, next.workspace, next.verifiedSession,
                    VaultLease.current(filePreview.lease))
            }, load = { it.previewDraftDockerInputs(filePreview.folder) })
    }
    val review = request
    if (review != null) {
        WorkReview(a,name,review.first,action,requireWindowFocus = true) { result ->
            request = null
            if (result != null) finished(action, result, review.second)
        }
        return
    }
    BackHandler { close() }
    val eligible = (!action.destructive || confirm) && (!action.compose || trusted) && draft.ready
    ScreenScaffold(s(action.label), name, close, actions = {
        if (action != EngineChange.Inspect) BottomActions(s(R.string.engine_review), {
            val approved = draft
            val approvedTag = when (approved.operation) {
                EngineChange.Build -> approved.second
                EngineChange.Pull -> explicitReviewedImageTag(approved.first)
                else -> null
            }
            val next = if (action == EngineChange.NewContainerFromImage) selectedImageCreate(a, approved)
                else remoteRequest(a, ActivityKind.Docker, action.note, approved::prepare)
            if (next != null) request = next to approvedTag
        }, enabled = eligible, danger = action.destructive)
    }) {
        if (action.first == null) {
            Text(readableOutput(current.label), color = Ink, style = Label)
            SelectionContainer { Text(current.id, Modifier.padding(vertical = 10.dp), color = Muted, style = Mono) }
        }
        if (action.first != null || action.second != null) Card {
            action.first?.let { id ->
                FieldRow(s(id), draft.first, last = action.second == null, onValue = {
                    if (it.length <= 512) { draft = draft.copy(first = it); trusted = false; confirm = false }
                })
            }
            if (action == EngineChange.Shell) {
                val label = s(R.string.engine_shell_script)
                Column(Modifier.padding(16.dp)) {
                    Text(label, style = Small, color = Dim)
                    BasicTextField(draft.second, { if (it.length <= 32_768) draft = draft.copy(second = it) },
                        Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 116.dp)
                            .semantics { contentDescription = label }, textStyle = Mono.copy(color = Ink),
                        cursorBrush = SolidColor(Blue))
                }
            } else action.second?.let { id ->
                FieldRow(s(id), draft.second, last = !action.containerCreate, onValue = {
                    if (it.length <= 512) { draft = draft.copy(second = it); trusted = false; confirm = false }
                })
            }
            if (action.containerCreate) {
                val limits = draft.resources
                FieldRow(s(R.string.engine_ports), draft.ports, onValue = { if (it.length <= 11) draft = draft.copy(ports = it) })
                FieldRow(s(R.string.engine_cpu), limits.cpu, onValue = {
                    if (it.length <= 3) draft = draft.copy(resources = draft.resources.copy(cpu = it))
                })
                FieldRow(s(R.string.engine_memory), limits.memory, onValue = {
                    if (it.length <= 7) draft = draft.copy(resources = draft.resources.copy(memory = it))
                })
                ToggleRow(R.drawable.ic_refresh_cw, s(R.string.engine_restart_policy),
                    s(R.string.engine_restart_hint), limits.restart) {
                    draft = draft.copy(resources = draft.resources.copy(restart = it))
                }
            }
        }
        if (action == EngineChange.Build) {
            val folder = remember(draft.first) { buildFilesFolder(draft.first) }
            val vault = VaultLease.owners.state.collectAsState().value
            val session = a.verifiedSession
            val canReview = folder != null && session != null && !a.covered && !a.preview &&
                VaultLease.current(vault.id)
            val openFiles: (() -> Unit)? = if (canReview) {
                {
                    if (a.verifiedSession === session && VaultLease.current(vault.id) && request == null &&
                        draft.first == folder && filesVisit == null) {
                        filesVisit = DockerBuildInputVisit(checkNotNull(folder), draft, a.workspace,
                            checkNotNull(session), vault.id)
                    }
                }
            } else null
            Spacer(Modifier.height(8.dp))
            Rows {
                ListRow(R.drawable.ic_file_text, s(R.string.engine_review_build_files),
                    s(if (folder == null) R.string.engine_review_build_files_path else R.string.engine_review_build_files_note),
                    Tone.Info, onClick = openFiles)
            }
        }
        if (!draft.resources.valid) Text(s(R.string.engine_limits_hint), color = Orange, style = Body)
        Spacer(Modifier.height(14.dp))
        InfoBanner(Tone.Warn, s(R.string.engine_actions), s(action.note), R.drawable.ic_triangle_alert)
        if (action.compose || action == EngineChange.Build || action == EngineChange.Save || action == EngineChange.Load)
            Text(s(R.string.engine_form_warning), Modifier.padding(vertical = 12.dp), color = Dim, style = Body)
        if (action.compose) Card {
            ToggleRow(R.drawable.ic_shield, s(R.string.engine_compose_review), s(R.string.engine_confirm_compose), trusted) {
                trusted = it
            }
        }
        if (action.destructive) Card {
            ToggleRow(R.drawable.ic_triangle_alert, s(action.label), s(R.string.engine_confirm_remove), confirm) { confirm = it }
        }
        if (action == EngineChange.Inspect && eligible) {
            SectionHeader(s(R.string.engine_rows))
            Rows {
                for (view in listOf(EnginePage.Services, EnginePage.Dependencies, EnginePage.Mounts)) {
                    ListRow(R.drawable.ic_scroll_text, s(view.title), draft.second, onClick = {
                        inspect(EngineLocation(view, draft.first, draft.second, draft.second))
                    })
                }
            }
        }
    }
}
