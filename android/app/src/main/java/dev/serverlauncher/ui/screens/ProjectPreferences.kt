package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.SavedServer
import uniffi.server_launcher_core.projectId
import uniffi.server_launcher_core.readNotebook
import uniffi.server_launcher_core.saveNotebook

internal class ProjectRecord(val id: String? = null, val book: ProjectBook? = null, val failed: Boolean = false) {
    val options = book?.entries?.get(id) ?: ProjectOptions()
}

@Composable
internal fun projectRecord(a: Actions, server: SavedServer, refresh: Int) = key(a.workspace, server, refresh) {
    produceState<ProjectRecord?>(null) {
        value = if (a.preview) ProjectRecord() else withContext(Dispatchers.IO) {
            var id: String? = null
            try {
                id = projectId(a.workspace, server.port)
                ProjectRecord(id, id?.let { ProjectBook.decode(readNotebook(a.workspace, "projects")) })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The service ID can still be used to inspect or stop a running project.
                ProjectRecord(id, failed = true)
            }
        }
    }.value
}

internal suspend fun saveProjectOptions(
    workspace: String, port: UShort, record: ProjectRecord, changed: ProjectOptions,
) = withContext(Dispatchers.IO) {
    val id = checkNotNull(record.id)
    val book = checkNotNull(record.book)
    check(projectId(workspace, port) == id)
    saveNotebook(workspace, "projects", book.original, book.replacement(id, changed))
}

@Composable
internal fun ProjectPreferences(a: Actions, server: SavedServer, record: ProjectRecord, close: (Boolean) -> Unit) {
    val options = record.options
    val scope = rememberCoroutineScope()
    val policy = options.policy
    var group by remember { mutableStateOf(options.group) }
    var custom by remember { mutableStateOf(policy != null) }
    var observe by remember { mutableStateOf(options.observePort) }
    var restart by remember { mutableStateOf(policy?.restartOnFailure == true) }
    var delay by remember { mutableStateOf((policy?.delay ?: 5).toString()) }
    var timeout by remember { mutableStateOf((policy?.stopTimeout ?: 30).toString()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    fun save() {
        if (busy || a.preview || record.id == null || record.book == null) return
        val changed = try {
            val start = when {
                a.deviceWorkspace -> policy
                !custom -> null
                else -> StartPolicy(restart, if (restart) delay.toInt() else 5, timeout.toInt())
            }
            options.copy(policy = start, observePort = observe, group = group.trim())
        } catch (_: IllegalArgumentException) {
            error = R.string.project_options_invalid
            return
        }
        busy = true
        scope.launch {
            try {
                saveProjectOptions(a.workspace, server.port, record, changed)
                close(true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { error = R.string.project_options_failed }
            finally { busy = false }
        }
    }
    val cancel = { if (!busy) close(false) }
    BackHandler { cancel() }
    ScreenScaffold(s(R.string.project_options), server.name, cancel, actions = {
        BottomActions(s(R.string.console_save), ::save, s(R.string.cancel_run), cancel,
            enabled = !busy && !a.preview, secondaryEnabled = !busy)
    }) {
        if (error != 0) WorkspaceNotice(s(R.string.project_check_input), s(error), true)
        if (busy) {
            Text(s(R.string.project_writing), style = Body, color = Muted)
            return@ScreenScaffold
        }
        Rows {
            FieldRow(s(R.string.project_group), group, last = true, onValue = {
                if (it.length <= 100) group = it
            })
        }
        if (!a.deviceWorkspace) {
            Spacer(Modifier.height(12.dp))
            Rows {
                ToggleRow(R.drawable.ic_activity, s(R.string.project_observe), s(R.string.project_observe_hint), observe) {
                    observe = it
                }
                ToggleRow(R.drawable.ic_settings, s(R.string.project_custom), s(R.string.project_custom_hint), custom) {
                    custom = it
                }
                if (custom) {
                    ToggleRow(R.drawable.ic_refresh_cw, s(R.string.project_retry), s(R.string.project_retry_hint), restart) {
                        restart = it
                    }
                    if (restart) FieldRow(s(R.string.project_retry_seconds), delay, onValue = {
                        if (it.length <= 2 && it.all(Char::isDigit)) delay = it
                    })
                    FieldRow(s(R.string.project_stop_seconds), timeout, last = true, onValue = {
                        if (it.length <= 3 && it.all(Char::isDigit)) timeout = it
                    })
                }
            }
            if (custom) {
                Spacer(Modifier.height(10.dp))
                Text(s(R.string.project_stop_warning), style = Body, color = Muted)
            }
        }
    }
}
