package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.SavedServer

internal class ProjectService(val id: String?, val state: RemoteRead<String>) {
    val unit = projectUnit(id)
    val fields = serviceFields(state.value.orEmpty())
    val matches = matchesProject(id, fields)
}

@Composable
internal fun ProjectInfo(a: Actions, server: SavedServer, local: Boolean, service: ProjectService, refresh: Int,
                         samples: Samples?, window: ListenerWindow?, dockerize: (() -> Unit)?,
                         buildInputs: (() -> Unit)?, preview: () -> Unit) {
    val snapshot = projectStatus(a,refresh,samples,window)
    val fields = service.fields.takeIf { service.matches }.orEmpty()
    val port = server.port.toInt()
    if (service.matches) {
        Card {
            Column(Modifier.padding(horizontal = 16.dp,vertical = 12.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(s(R.string.service_cpu_time),Modifier.weight(1f),style = Label,color = Muted)
                    val active = fields["ActiveState"]
                    if (!active.isNullOrEmpty()) StatusChip(active,serviceTone(active))
                }
                Text(serviceCpu(fields["CPUUsageNSec"]) ?: "–",style = Title,color = Ink)
                fields["ActiveEnterTimestamp"]?.let { Text(s(R.string.project_overview_active_since,it),style = Body,color = Muted) }
            }
        }
        Spacer(Modifier.height(12.dp))
        val projectId = service.id
        if (projectId != null && !local && a.verifiedSession != null && !a.covered && !a.preview &&
            fields["ActiveState"] == "active") {
            ProjectCpuCard(a,server,projectId,refresh)
            Spacer(Modifier.height(12.dp))
        }
    }

    ProjectMetricTiles(port,fields)
    Spacer(Modifier.height(12.dp))

    Rows {
        ProjectRow(server,snapshot) { a.go(if (local) Page.Console else Page.Listeners) }
        ListRow(R.drawable.ic_folder,s(R.string.project_overview_folder),server.cwd,Tone.Warn,wrapTitle = true)
        FieldRow(s(R.string.command),server.command,last = true)
        if (buildInputs != null) ListRow(R.drawable.ic_files_code, s(R.string.project_build_inputs),
            s(R.string.project_build_inputs_entry), Tone.Info, onClick = buildInputs, wrapTitle = true)
        if (dockerize != null) ListRow(R.drawable.ic_file_text,s(R.string.recipe_project_title),
            s(R.string.recipe_stack),Tone.Info,onClick = dockerize,wrapTitle = true)
        if (!local && !a.preview && !a.covered && service.matches && fields["ActiveState"] == "active") {
            ProjectPreviewEntry(snapshot, port, preview)
        }
    }
    Spacer(Modifier.height(12.dp))
    Text(s(R.string.project_port_note),style = Body,color = Muted)
    Spacer(Modifier.height(14.dp))
    if (local) {
        if (!a.preview && snapshot.ports.portState(port) == PortState.Listening) LocalPreview(port)
        WorkspaceNotice(s(R.string.termux),s(R.string.project_terminal_detail))
    } else if (service.unit == null) {
        WorkspaceNotice(s(R.string.project_managed),s(R.string.project_missing_id))
    } else {
        SectionHeader(s(R.string.project_managed))
        when {
            service.matches -> fields["NRestarts"]?.let { KeyValueCard(s(R.string.service_restarts) to it) }
            service.state.error != 0 || service.state.value == null -> RemoteReadStatus(a,service.state)
            service.fields["LoadState"] == "loaded" -> WorkspaceNotice(s(R.string.service_unavailable),
                s(R.string.project_unit_mismatch),true)
            else -> Text(s(R.string.project_unconfirmed),style = Body,color = Muted)
        }
        Spacer(Modifier.height(12.dp))
        Text(s(R.string.project_managed_detail),style = Body,color = Muted)
    }
}

/** Use only the current SSH inventory, not a guessed localhost route from a port number. */
@Composable
internal fun ProjectPreviewEntry(snapshot: ProjectStatus, port: Int, open: () -> Unit) {
    if (port < 1024 || snapshot.ports.portState(port) != PortState.Listening) return
    if (port in snapshot.exactLoopbackPorts) {
        ListRow(R.drawable.ic_globe, s(R.string.project_http_preview), s(R.string.project_http_target, port),
            Tone.Info, onClick = open)
    } else {
        ListRow(R.drawable.ic_lock, s(R.string.project_http_unavailable),
            s(R.string.project_http_binding_needed, port), Tone.Warn, wrapTitle = true)
    }
}

@Composable
private fun ProjectMetricTiles(port: Int, fields: Map<String,String>) {
    val memory = serviceMemory(fields["MemoryCurrent"]) ?: "–"
    val pid = fields["MainPID"]?.toULongOrNull()?.takeIf { it > 0uL }?.toString() ?: "–"
    val stats = listOf(Triple(s(R.string.memory),memory,Ink),Triple(s(R.string.project_overview_configured_port),port.toString(),Blue),
        Triple(s(R.string.service_pid),pid,Ink))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 280.dp * LocalDensity.current.fontScale) 3 else 1
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (group in stats.chunked(columns)) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((name,value,color) in group) StatTile(name,value,Modifier.weight(1f),color = color)
                }
            }
        }
    }
}
