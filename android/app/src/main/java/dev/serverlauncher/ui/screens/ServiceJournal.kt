package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.serverlauncher.R
import dev.serverlauncher.data.messageId
import dev.serverlauncher.data.outputChunks
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import uniffi.server_launcher_core.*

internal data class RemoteRead<T>(val value: T? = null, val error: Int = 0)

@Composable
internal fun <T> remoteRead(
    a: Actions, identity: Any, refresh: Int, follow: Boolean = false,
    read: suspend (Session) -> T
): RemoteRead<T> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val session = a.connection?.session
    if (a.deviceWorkspace) return RemoteRead(error = R.string.select_linux)
    if (a.connection == null) return RemoteRead(error = R.string.connect_first)
    if (session == null) return RemoteRead(error = a.connection.error.takeIf { it != 0 } ?: R.string.connect_first)
    return key(a.workspace, session, lifecycle, identity, refresh, follow, a.covered) {
        produceState(RemoteRead<T>()) {
            if (a.covered || a.preview) return@produceState
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    do {
                        value = try {
                            RemoteRead(read(session))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: RemoteException) {
                            RemoteRead(error = e.messageId())
                        } catch (_: Exception) {
                            RemoteRead(error = R.string.remote_failed)
                        }
                        if (follow && value.error == 0) delay(5_000) else awaitCancellation()
                    } while (true)
                } finally {
                    value = RemoteRead()
                }
            }
        }.value
    }
}

@Composable
internal fun RemoteReadStatus(a: Actions, state: RemoteRead<*>) {
    when {
        state.error != 0 -> Rows {
            ListRow(R.drawable.ic_link, s(R.string.project_ssh_status), s(state.error), Tone.Warn,
                if (a.deviceWorkspace) a.panel else ({ a.go(Page.Overview) }))
        }
        state.value == null -> Text(s(R.string.service_loading), style = Body, color = Muted)
    }
}

/** Read the last journal snapshot only while the screen is visible. Saving is always user-initiated. */
@Composable
internal fun ServiceJournal(a: Actions, user: Boolean, unit: String, refresh: Int, header: @Composable () -> Unit = {}) {
    var follow by remember(unit, user) { mutableStateOf(false) }
    var query by remember(unit, user) { mutableStateOf("") }
    val save = rememberTextExport("text/plain", "service-journal.txt")
    val state = remoteRead(a, user to unit, refresh, follow) { it.unitDetails(user, unit, UnitView.JOURNAL) }
    val text = state.value.orEmpty()
    val matching = remember(text, query) {
        if (query.isBlank()) text else text.lineSequence().filter { it.contains(query.trim(), true) }.joinToString("\n")
    }
    val chunks = remember(matching) { outputChunks(matching) }
    val list = rememberLazyListState()
    LaunchedEffect(matching, follow) {
        if (follow && query.isBlank() && chunks.isNotEmpty()) list.scrollToItem(chunks.size + 1)
    }
    LazyColumn(Modifier.fillMaxSize(), state = list) {
        item {
            header()
            ProjectSearch(query, s(R.string.service_search_journal)) { query = it }
            Spacer(Modifier.height(12.dp))
            Rows {
                ToggleRow(R.drawable.ic_refresh_cw, s(R.string.service_follow), s(R.string.service_follow_hint), follow) {
                    follow = it
                }
            }
            SectionHeader(s(R.string.service_journal_title))
            RemoteReadStatus(a, state)
            if (state.value != null && matching.isBlank()) Text(s(R.string.service_empty_journal), style = Body, color = Dim)
        }
        outputBlocks(chunks)
        if (matching.isNotBlank()) item {
            Spacer(Modifier.height(14.dp))
            Rows {
                ListRow(R.drawable.ic_file_text, s(R.string.service_save_journal), s(R.string.service_journal_privacy),
                    Tone.Warn, { save(matching) })
            }
        }
    }
}
