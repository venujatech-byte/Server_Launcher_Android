package dev.serverlauncher.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.serverlauncher.R
import dev.serverlauncher.data.ListenerWindow
import dev.serverlauncher.data.PortState
import dev.serverlauncher.data.portState
import dev.serverlauncher.data.projectListenerInventory
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.SavedServer
import uniffi.server_launcher_core.localRunning

internal data class ProjectStatus(
    val ports: Set<Int>? = null, val checking: Boolean = false, val exactLoopbackPorts: Set<Int> = emptySet(),
    val readFailed: Boolean = false,
)

@Composable
internal fun projectStatus(a: Actions, refresh: Int = 0, samples: Samples? = null,
                           window: ListenerWindow? = null): ProjectStatus {
    if (a.preview) return remember(samples) {
        ProjectStatus(samples?.servers?.filter { it.running }?.map { it.port }?.toSet())
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val session = a.verifiedSession
    val projects = a.servers
    val local = a.deviceWorkspace
    // Key the snapshot, not just the effect. No frame of another workspace's results on switch.
    return key(a.workspace, projects, lifecycle, session, refresh, a.covered, window) {
        produceState(ProjectStatus()) {
            if (a.covered || projects.isEmpty() || (!local && session == null)) return@produceState
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                value = ProjectStatus(checking = true)
                try {
                    if (local) {
                        // Check only saved loopback ports, with at most four in flight.
                        val ports = buildSet {
                            for (batch in projects.chunked(4)) {
                                currentCoroutineContext().ensureActive()
                                val found = batch.map { project ->
                                    async(Dispatchers.IO) {
                                        project.port.toInt().takeIf { localRunning(project.port) }
                                    }
                                }.awaitAll()
                                addAll(found.filterNotNull())
                            }
                        }
                        value = ProjectStatus(ports)
                    } else if (session != null) {
                        // Reuse the authenticated host's socket list, never connect to a remote port.
                        while (true) {
                            val inventory = projectListenerInventory(session.listeners())
                            val retry = window?.retry(inventory.tcpPorts, SystemClock.elapsedRealtime()) == true
                            value = ProjectStatus(inventory.tcpPorts, checking = retry,
                                exactLoopbackPorts = inventory.exactLoopbackPorts)
                            if (!retry) break
                            delay(2_000)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    value = ProjectStatus(readFailed = true)
                }
                try { awaitCancellation() } finally { value = ProjectStatus() }
            }
        }.value
    }
}

@Composable
fun runningPorts(a: Actions): Set<Int>? = projectStatus(a).ports

@Composable
internal fun ProjectRow(server: SavedServer, snapshot: ProjectStatus, open: () -> Unit) {
    val port = server.port.toInt()
    val state = snapshot.ports.portState(port)
    val tone = if (state == PortState.Listening) Tone.Good else Tone.Quiet
    val label = when {
        snapshot.checking -> R.string.project_checking
        state == PortState.Listening -> R.string.project_listening
        state == PortState.Quiet -> R.string.project_quiet
        else -> R.string.not_checked
    }
    val runtime = server.command.substringBefore(' ')
    ListRow(R.drawable.ic_box, server.name, s(R.string.port_detail, runtime, port), tone, open) {
        StatusChip(s(label), tone)
    }
}

@Composable
internal fun ProjectSearch(value: String, placeholder: String, onValue: (String) -> Unit) {
    SearchField(value, placeholder, onValue) {
        if (value.isNotEmpty()) IconButton({ onValue("") }) {
            Glyph(R.drawable.ic_x, description = s(R.string.clear_search))
        }
    }
}

@Composable
internal fun WorkspaceNotice(title: String, text: String, error: Boolean = false) {
    InfoBanner(if (error) Tone.Danger else Tone.Info, title, text,
        if (error) R.drawable.ic_triangle_alert else R.drawable.ic_info)
    Spacer(Modifier.height(12.dp))
}
