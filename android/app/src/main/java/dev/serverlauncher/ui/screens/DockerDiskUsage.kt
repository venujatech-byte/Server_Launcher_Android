package dev.serverlauncher.ui.screens

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.DockerDiskCategory

@Composable
internal fun DockerDiskUsage(a: Actions, name: String, back: () -> Unit) {
    var refresh by remember { mutableIntStateOf(0) }
    val disk = remoteRead(a, "docker-disk-usage", refresh) { it.dockerDiskReport() }
    val context = LocalContext.current
    val unavailable = s(R.string.engine_disk_unavailable)
    val quantity: (ULong?) -> String = { bytes ->
        bytes?.takeIf { it <= Long.MAX_VALUE.toULong() }
            ?.let { Formatter.formatShortFileSize(context, it.toLong()) } ?: unavailable
    }
    ScreenScaffold(s(R.string.engine_storage), name, back, trailing = {
        IconButton({ refresh++ }, enabled = a.verifiedSession != null && (disk.value != null || disk.error != 0)) {
            Glyph(R.drawable.ic_refresh_cw, description = s(R.string.engine_refresh))
        }
    }) {
        val report = disk.value
        if (report == null) {
            when (disk.error) {
                0 -> Text(s(R.string.engine_disk_reading), color = Muted, style = Body)
                R.string.remote_failed -> WorkspaceNotice(s(R.string.engine_storage), s(R.string.engine_disk_no_report), true)
                R.string.engine_disk_deadline -> WorkspaceNotice(s(R.string.engine_storage), s(disk.error), true)
                R.string.engine_docker_socket_denied, R.string.engine_docker_sudo_password_required ->
                    WorkspaceNotice(s(R.string.engine_storage),
                        s(disk.error) + "\n" + s(R.string.engine_disk_review_access), true)
                else -> RemoteReadStatus(a, disk)
            }
        } else {
            KeyValueCard(
                s(R.string.engine_disk_reported_total) to quantity(report.usedBytes),
                s(R.string.engine_disk_reported_reclaimable) to quantity(report.reclaimableBytes),
            )
            Spacer(Modifier.height(14.dp))
            SectionHeader(s(R.string.engine_disk_host, name))
            Rows {
                for (entry in report.entries) {
                    val title = when (entry.category) {
                        DockerDiskCategory.IMAGES -> R.string.engine_images
                        DockerDiskCategory.CONTAINERS -> R.string.engine_containers
                        DockerDiskCategory.LOCAL_VOLUMES -> R.string.engine_disk_volumes
                        DockerDiskCategory.BUILD_CACHE -> R.string.engine_disk_build_cache
                    }
                    val caption = when {
                        entry.active != null && entry.totalCount != null ->
                            s(R.string.engine_disk_active_total, entry.active.toString(), entry.totalCount.toString())
                        entry.totalCount != null -> s(R.string.engine_disk_count, entry.totalCount.toString())
                        else -> s(R.string.engine_disk_count_unknown)
                    }
                    ListRow(R.drawable.ic_database, s(title), caption, Tone.Info) {
                        Text(quantity(entry.usedBytes), color = Ink, style = Label)
                    }
                    KeyValueCard(s(R.string.engine_disk_reported_reclaimable) to quantity(entry.reclaimableBytes))
                }
            }
            Spacer(Modifier.height(12.dp))
            WorkspaceNotice(s(R.string.engine_storage), s(R.string.engine_disk_note))
        }
    }
}
