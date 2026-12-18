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
import androidx.compose.ui.window.DialogProperties
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.Session

@Composable
internal fun ReviewDownload(
    state: FileWorkspace, host: String, review: FileDocumentReview<DocumentTransfer.Download>, owner: Session,
) {
    val request = review.request
    val cancel = { state.clearDocumentReview(review) }
    AlertDialog(onDismissRequest = cancel, properties = fileDialog, containerColor = SurfaceColor,
        title = { Text(s(R.string.file_review_download)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(s(R.string.file_workspace,host),style = Label,color = Ink)
                Text(childPath(request.folder,request.name),style = Mono,color = Ink)
                Text(fileSize(request.expected),style = Body,color = Muted)
                Text(s(R.string.file_phone_destination),style = Label,color = Ink)
                Text(request.destination.displayName,style = Mono,color = Ink)
                Text(request.destination.uri.authority.orEmpty(),style = Mono,color = Muted)
                Text(s(R.string.file_empty_target),style = Body,color = Muted)
            }
        },
        dismissButton = { TextButton(cancel) { Text(s(R.string.cancel_run)) } },
        confirmButton = {
            val focused = reviewWindowFocus(review,cancel)
            TextButton({ state.approvedDownload(review,owner,focused) },
                enabled = !state.busy && state.showsDocumentReview(review,owner) && focused()) {
                Text(s(R.string.file_download))
            }
        })
}

@Composable
internal fun UploadReview(
    state: FileWorkspace, host: String, review: FileDocumentReview<List<DocumentTransfer.Upload>>, owner: Session,
) {
    val requests = review.request
    val folder = requests.first().folder
    val names = remember(review) { requests.map { it.name }.toMutableStateList() }
    val existing = remember(folder,state.directory) { state.existing(folder) }
    val size = remember(requests) { totalTransferSize(requests.map { it.expected }) }
    val allowed = uploadNamesAllowed(folder,names,existing)
    val cancel = { state.clearDocumentReview(review) }
    // Stabilize the outer width before measuring editable rows; wrap-content dialogs can loop.
    AlertDialog(onDismissRequest = cancel, containerColor = SurfaceColor,
        modifier = Modifier.padding(horizontal = 20.dp).widthIn(max = 560.dp).fillMaxWidth(),
        properties = DialogProperties(usePlatformDefaultWidth = false,securePolicy = protectedDialogPolicy),
        title = { Text(s(R.string.file_review_upload)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s(R.string.file_target,host),style = Label,color = Ink)
                Text(folder,style = Mono,color = Muted)
                Text(s(R.string.file_batch_size,names.size,fileSize(size)),color = Ink,style = Label)
                Text(s(R.string.file_batch_policy),color = Muted,style = Body)
                requests.forEachIndexed { index, request ->
                    val name = names[index]
                    Text(s(R.string.file_review_details,request.document.displayName,fileSize(request.expected)),color = Ink,style = Body)
                    FieldRow(s(R.string.file_name),name,last = true,onValue = { names[index] = it })
                    when {
                        !validDestination(folder,name) -> Text(s(R.string.file_invalid_destination),color = Red)
                        name in existing -> Text(s(R.string.file_exists),color = Red)
                        names.count { it == name } > 1 -> Text(s(R.string.file_duplicate),color = Red)
                        else -> Text(childPath(folder,name),style = Mono,color = Muted)
                    }
                }
            }
        },
        dismissButton = { TextButton(cancel) { Text(s(R.string.cancel_run)) } },
        confirmButton = {
            val focused = reviewWindowFocus(review,cancel)
            TextButton({ state.approvedUpload(review,owner,names.toList(),focused) },
                enabled = allowed && !state.busy && state.showsDocumentReview(review,owner) && focused()) {
                Text(s(R.string.file_upload))
            }
        })
}

@Composable
internal fun Transfers(state: FileWorkspace) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.transfer?.let { task ->
            item {
                val finalizingZip = task.finalizingZip
                SectionHeader(s(if (finalizingZip) R.string.file_compress_finalizing else task.type.progress),
                    s(R.string.cancel_run), state::cancel)
                Text(task.name,color = Ink,style = Label)
                val size = task.expected
                if (finalizingZip || size == null || size == 0uL) LinearProgressIndicator(Modifier.fillMaxWidth(),color = Blue)
                else LinearProgressIndicator(progress = { (task.done.toDouble() / size.toDouble()).toFloat().coerceIn(0f,1f) },
                    modifier = Modifier.fillMaxWidth(),color = Blue)
                val done = fileSize(task.done)
                val total = fileSize(size)
                Text(if (task.type == TransferType.Compress) s(R.string.file_compress_source_progress,done,total)
                    else "$done / $total",style = Mono,color = Muted)
                if (!finalizingZip) task.speed?.let { Text(s(R.string.file_speed,fileSize(it)),style = Mono,color = Muted) }
                Text(s(R.string.file_keep_open),style = Body,color = Muted)
            }
        }
        if (state.waiting.isNotEmpty()) {
            item { Text(s(R.string.file_waiting,state.waiting.size),style = Label,color = Ink) }
            items(state.waiting) { row ->
                Rows { ListRow(row.type.icon,row.name,fileSize(row.expected),Tone.Info) }
            }
        }
        if (state.history.isNotEmpty()) {
            item { SectionHeader(s(R.string.file_history),s(R.string.file_clear),state::clearHistory) }
            items(state.history) { row ->
                val (label, tone) = when (row.status) {
                    ActivityResultCode.Success -> R.string.file_finished to Tone.Good
                    ActivityResultCode.Warning -> R.string.file_unconfirmed to Tone.Warn
                    ActivityResultCode.Cancelled -> (if (row.skipped) R.string.file_skipped else R.string.file_cancelled) to Tone.Warn
                    else -> R.string.file_failed to Tone.Danger
                }
                Rows {
                    val done = fileSize(row.done)
                    val amount = if (row.type == TransferType.Compress) s(R.string.file_compress_source_read,done) else done
                    ListRow(row.type.icon,row.name,s(row.type.label) + " · " + amount,tone) {
                        StatusChip(s(label),tone,false)
                    }
                }
                if (!row.skipped && row.status != ActivityResultCode.Success)
                    Text(s(if (row.status == ActivityResultCode.Warning) R.string.file_unconfirmed_help else R.string.file_keep_open),
                        Modifier.padding(8.dp),style = Body,color = Muted)
            }
        } else if (state.transfer == null && state.waiting.isEmpty()) item { Text(s(R.string.file_no_history),color = Muted,style = Body) }
    }
}
