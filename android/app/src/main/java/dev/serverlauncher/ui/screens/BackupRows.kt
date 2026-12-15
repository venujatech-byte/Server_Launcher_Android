package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultHistory
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import uniffi.server_launcher_core.ArchiveSummary

@Composable
private fun stamp(seconds: ULong) = remember(seconds, Locale.getDefault()) {
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(seconds.toLong() * 1000))
}

@Composable
internal fun ArchiveCounts(summary: ArchiveSummary) {
    InfoBanner(Tone.Good, s(R.string.archive_safe),
        if (summary.createdSeconds == 0uL) s(R.string.archive_safety) else stamp(summary.createdSeconds))
    Spacer(Modifier.height(14.dp))
    KeyValueCard(
        s(R.string.hosts) to summary.hosts.toString(),
        s(R.string.archive_count_projects) to summary.projects.toString(),
        s(R.string.archive_count_notes) to summary.notebooks.toString(),
        s(R.string.archive_count_credentials) to summary.credentials.toString(),
        s(R.string.archive_excluded) to summary.omittedCredentials.toString()
    )
    Spacer(Modifier.height(14.dp))
    InfoBanner(Tone.Warn, s(R.string.archive_warning), s(R.string.archive_warning_hint), R.drawable.ic_triangle_alert)
}

@Composable
internal fun BackupRows(
    history: VaultHistory, busy: Boolean, canRestore: Boolean,
    pick: (Boolean) -> Unit, schedule: (Boolean) -> Unit, inspect: (ULong) -> Unit
) {
    Rows {
        ListRow(R.drawable.ic_database, s(R.string.archive_create), s(R.string.archive_create_hint),
            onClick = { pick(true) })
        ListRow(R.drawable.ic_folder, s(R.string.archive_restore), s(R.string.archive_restore_hint),
            tone = if (canRestore) Tone.Violet else Tone.Quiet,
            onClick = if (canRestore) ({ pick(false) }) else null)
    }
    Spacer(Modifier.height(14.dp))
    Card {
        ToggleRow(R.drawable.ic_refresh_cw, s(R.string.archive_auto), s(R.string.archive_auto_hint),
            history.automatic, schedule)
        Text(s(R.string.archive_auto_note), Modifier.padding(16.dp, 4.dp, 16.dp, 14.dp), color = Muted, style = Body)
    }
    if (history.failed) Text(s(R.string.archive_schedule_failed), Modifier.padding(12.dp), color = Orange, style = Body)
    Spacer(Modifier.height(20.dp))
    SectionHeader(s(R.string.archive_history))
    if (history.copies.isEmpty() && !busy)
        Text(s(R.string.archive_history_empty), color = Dim, style = Body)
    else Rows {
        for (copy in history.copies) {
            val safety = copy.createdSeconds == 0uL
            val open: (() -> Unit)? = if (copy.verified && canRestore && !busy)
                ({ inspect(copy.createdSeconds) }) else null
            ListRow(if (safety) R.drawable.ic_shield else R.drawable.ic_database,
                if (safety) s(R.string.archive_safety) else stamp(copy.createdSeconds),
                s(if (safety) R.string.archive_safety_hint else R.string.archive_managed),
                if (copy.verified) Tone.Good else Tone.Warn, open) {
                StatusChip(s(if (copy.verified) R.string.archive_verified else R.string.archive_unverified),
                    if (copy.verified) Tone.Good else Tone.Warn, false)
            }
        }
    }
}
