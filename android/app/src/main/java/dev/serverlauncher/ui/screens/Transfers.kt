package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*

@Composable
internal fun UploadReview(state: FileWorkspace, host: String, request: DocumentTransfer.Upload) {
    var name by remember(request) { mutableStateOf(request.name) }
    val cancel = { state.review = null }
    AlertDialog(onDismissRequest = cancel, properties = fileDialog, containerColor = SurfaceColor,
        title = { Text(s(R.string.file_review_upload)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s(R.string.file_review_details,request.document.displayName,fileSize(request.expected)),color = Muted,style = Body)
                Text(s(R.string.file_target,host),style = Label,color = Ink)
                Text(request.folder,style = Mono,color = Muted)
                FieldRow(s(R.string.file_name),name,last = true,onValue = { name = it })
                if (!validFileName(name)) Text(s(R.string.file_invalid),color = Red)
            }
        },
        dismissButton = { TextButton(cancel) { Text(s(R.string.cancel_run)) } },
        confirmButton = { TextButton({ cancel(); state.copy(request.copy(name = name)) },enabled = validFileName(name)) {
            Text(s(R.string.file_upload))
        } })
}

@Composable
internal fun Transfers(state: FileWorkspace) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.transfer?.let { task ->
            item {
                SectionHeader(s(if (task.upload) R.string.file_sending else R.string.file_receiving),
                    s(R.string.cancel_run), state::cancel)
                Text(task.name,color = Ink,style = Label)
                val size = task.expected
                if (size == null || size == 0uL) LinearProgressIndicator(Modifier.fillMaxWidth(),color = Blue)
                else LinearProgressIndicator(progress = { (task.done.toDouble() / size.toDouble()).toFloat().coerceIn(0f,1f) },
                    modifier = Modifier.fillMaxWidth(),color = Blue)
                Text(fileSize(task.done) + " / " + fileSize(size),style = Mono,color = Muted)
                Text(s(R.string.file_keep_open),style = Body,color = Muted)
            }
        }
        if (state.history.isNotEmpty()) {
            item { SectionHeader(s(R.string.file_history),s(R.string.file_clear),state::clearHistory) }
            items(state.history) { row ->
                val (label, tone) = when (row.status) {
                    ActivityResultCode.Success -> R.string.file_finished to Tone.Good
                    ActivityResultCode.Cancelled -> R.string.file_cancelled to Tone.Warn
                    else -> R.string.file_failed to Tone.Danger
                }
                Rows {
                    ListRow(if (row.upload) R.drawable.ic_arrow_up_right else R.drawable.ic_smartphone,row.name,
                        s(if (row.upload) R.string.file_upload else R.string.file_download) + " · " + fileSize(row.done),tone) {
                        StatusChip(s(label),tone,false)
                    }
                }
                if (row.status != ActivityResultCode.Success)
                    Text(s(R.string.file_keep_open),Modifier.padding(8.dp),style = Body,color = Muted)
            }
        } else if (state.transfer == null) item { Text(s(R.string.file_no_history),color = Muted,style = Body) }
    }
}
