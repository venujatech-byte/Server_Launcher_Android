package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.TransferCardPhase
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*

internal fun transferPhaseLabel(type: TransferType, phase: TransferCardPhase): Int = when (phase) {
    TransferCardPhase.Moving -> type.progress
    TransferCardPhase.Confirming -> R.string.file_transfer_confirming
    TransferCardPhase.FinalizingArchive -> R.string.file_compress_finalizing
    TransferCardPhase.Stopping -> R.string.file_transfer_stopping
}

@Composable
internal fun ActiveTransfer(task: TransferRow, cancel: () -> Unit) {
    val total = task.expected
    val display = task.activeDisplay
    val progress = display.fraction
    val phase = s(transferPhaseLabel(task.type,display.phase))
    val direction = when (task.type) {
        TransferType.Upload -> s(R.string.file_transfer_direction,s(R.string.phone),s(R.string.file_remote))
        TransferType.Download -> s(R.string.file_transfer_direction,s(R.string.file_remote),s(R.string.phone))
        TransferType.Copy, TransferType.Compress -> s(R.string.file_transfer_on_host)
    }
    val icon = when (task.type) {
        TransferType.Upload -> R.drawable.ic_files_upload
        TransferType.Download -> R.drawable.ic_files_download
        TransferType.Copy -> R.drawable.ic_copy
        TransferType.Compress -> R.drawable.ic_files_archive
    }
    SectionHeader(s(R.string.file_transfer_active))
    Card {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val roomy = maxWidth >= 305.dp * LocalDensity.current.fontScale
            Column {
                ListRow(icon,readableOutput(task.name),direction) { if (roomy) StatusChip(phase,Tone.Info) }
                if (!roomy) Box(Modifier.padding(start = 16.dp,bottom = 4.dp)) { StatusChip(phase,Tone.Info) }
            }
        }
        Column(Modifier.padding(start = 16.dp,end = 16.dp,top = 6.dp,bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val speed = task.speed?.takeIf { display.phase == TransferCardPhase.Moving }
            if (progress != null || total == null || speed != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val label = progress?.let { s(R.string.explorer_percent,(it * 100).toInt()) }
                        ?: if (total == null) s(R.string.file_unknown) else ""
                    Text(label,Modifier.weight(1f),style = if (progress == null) Label else Title,color = Ink)
                    if (speed != null) Text(s(R.string.file_speed,fileSize(speed)),Modifier.weight(1f,fill = false),
                        style = Body,color = Muted,textAlign = TextAlign.End)
                }
            }
            val bar = Modifier.fillMaxWidth().height(6.dp)
            if (progress == null) LinearProgressIndicator(bar,color = Blue,trackColor = Neutral)
            else LinearProgressIndicator(progress = { progress },modifier = bar,color = Blue,trackColor = Neutral)
            val done = fileSize(task.done)
            val size = fileSize(total)
            val amount = when {
                task.type == TransferType.Compress -> s(R.string.file_compress_source_progress,done,size)
                total == null -> s(R.string.file_transfer_bytes,done)
                else -> s(R.string.file_transfer_bytes_of,done,size)
            }
            Text(amount,style = Body,color = Muted)
        }
    }
    Spacer(Modifier.height(14.dp))
    BottomActions(s(R.string.file_transfer_cancel),cancel,danger = true,icon = R.drawable.ic_x,
        enabled = display.phase != TransferCardPhase.Stopping)
    Spacer(Modifier.height(14.dp))
    InfoBanner(Tone.Info,s(R.string.file_transfer_keep_open),s(R.string.file_transfer_interrupted),R.drawable.ic_info)
}
