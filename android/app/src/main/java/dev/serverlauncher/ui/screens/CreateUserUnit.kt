package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.data.outputChunks
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.userUnitDraft

/** A restricted, non-root template. The native core produces both the preview and the install bytes. */
private data class UnitDraft(
    val name: String = "",
    val directory: String = "",
    val program: String = "",
    val arguments: String = "",
    val restart: Boolean = false
) {
    val args get() = arguments.split(' ').filter(String::isNotEmpty)
    val filename get() = name.removeSuffix(".service") + ".service"
    fun render() = userUnitDraft(name, directory, program, args, restart)
}

@Composable
internal fun CreateUserUnit(a: Actions, target: String, back: () -> Unit) {
    var entry by remember { mutableStateOf(UnitDraft()) }
    var invalid by remember { mutableStateOf(false) }
    var file by remember { mutableStateOf<String?>(null) }
    var review by remember { mutableStateOf<WorkRequest?>(null) }
    var output by remember { mutableStateOf<ExecutionOutput?>(null) }
    output?.let { done ->
        ExecutionResult(target, done, back)
        return
    }
    review?.let { task ->
        WorkReview(a, target, task) { result -> output = result; review = null }
        return
    }
    val text = file
    val latest by rememberUpdatedState(a)
    val owner = a.verifiedSession
    val host = a.connection?.host
    val account = if (owner == null) null else host?.takeIf { it.id == a.workspace }
        ?.config?.takeIf { it.id == a.workspace }?.user
    val install = account != null && account.isNotBlank() && account != "root"
    val stages = listOf(s(R.string.unit_step_details),s(R.string.unit_step_review),s(R.string.unit_step_apply))
    val close = { if (text == null) back() else file = null }
    BackHandler { close() }
    fun update(value: UnitDraft) {
        entry = value
        invalid = false
    }
    if (text != null) {
        val save = rememberTextExport("text/plain", entry.filename)
        val chunks = remember(text) { outputChunks(text) }
        ScreenScaffold(entry.filename, target, close, scroll = false, actions = {
            BottomActions(s(R.string.unit_review_install), {
                if (install && owner != null && !latest.covered && latest.verifiedSession === owner && file === text && review == null) {
                    val snapshot = entry
                    review = remoteRequest(latest,ActivityKind.Service,R.string.unit_install_notice) { session ->
                        session.prepareCreateUnit(snapshot.name,snapshot.directory,snapshot.program,snapshot.args,snapshot.restart)
                    }
                }
            },s(R.string.unit_save_file),{ save(text) },enabled = install)
        }) {
            Stepper(stages,1)
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    WorkspaceNotice(s(R.string.unit_review_file),s(R.string.unit_install_notice))
                    if (!install) Text(s(R.string.unit_verified_account),style = Body,color = Muted)
                }
                outputBlocks(chunks)
            }
        }
        return
    }
    ScreenScaffold(s(R.string.unit_create), target, close, actions = {
        BottomActions(s(R.string.unit_review_file), {
            file = entry.render()
            invalid = file == null
        }, s(R.string.cancel_run), close)
    }) {
        Stepper(stages,0)
        if (invalid) WorkspaceNotice(s(R.string.project_check_input), s(R.string.unit_grammar), true)
        Rows {
            FieldRow(s(R.string.unit_name), entry.name, onValue = { if (it.length <= 88) update(entry.copy(name = it)) })
            FieldRow(s(R.string.unit_run_as),account ?: s(R.string.unit_verified_account))
            FieldRow(s(R.string.unit_workdir), entry.directory, onValue = { if (it.length <= 512) update(entry.copy(directory = it)) })
            FieldRow(s(R.string.unit_program), entry.program, onValue = { if (it.length <= 512) update(entry.copy(program = it)) })
            FieldRow(s(R.string.unit_args), entry.arguments, last = true, onValue = { if (it.length <= 8224) update(entry.copy(arguments = it)) })
        }
        Spacer(Modifier.height(14.dp))
        Rows {
            ToggleRow(R.drawable.ic_refresh_cw, s(R.string.unit_restart), s(R.string.unit_retry), entry.restart) {
                update(entry.copy(restart = it))
            }
            ListRow(R.drawable.ic_power,s(R.string.unit_boot_option),s(R.string.unit_boot_off)) {
                StatusChip(s(R.string.off),Tone.Quiet)
            }
        }
        Spacer(Modifier.height(14.dp))
        WorkspaceNotice(s(R.string.unit_user_only), s(R.string.unit_template_detail))
    }
}
