package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.FieldRow
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.Session

internal enum class SftpChange(val title: Int, val description: Int) {
    Move(R.string.file_move,R.string.file_move_help),
    Rename(R.string.file_rename_review,R.string.file_move_help),
    Compress(R.string.file_compress_single,R.string.file_compress_single_help),
    Copy(R.string.file_copy,R.string.file_copy_help),
    Restrict(R.string.file_restrict,R.string.file_restrict_help),
}

@Composable
internal fun SftpFileReview(
    state: FileWorkspace, owner: Session, endpoint: String, file: ReviewedFile, change: SftpChange, back: () -> Unit, close: () -> Unit,
) {
    val original = file.entry.permissions ?: 0u
    var mode by remember(file) { mutableStateOf(original) }
    var folder by remember(file) { mutableStateOf(file.folder) }
    var name by remember(file,change) {
        val originalName = file.entry.name
        val archive = "${originalName}.zip".takeIf(::validFileName) ?: "archive.zip"
        mutableStateOf(if (change == SftpChange.Compress) archive else originalName)
    }
    val source = childPath(file.folder,file.entry.name)
    val path = if (validDestination(folder,name)) childPath(folder,name) else null
    val allowed = state.canReview(owner,file) && when (change) {
        SftpChange.Restrict -> canRestrictMode(original,mode)
        SftpChange.Compress -> path != null && path != source && file.entry.size?.let { it <= FILE_ZIP_LIMIT } == true && zipEntryNameAllowed(file.entry.name) &&
            name.endsWith(".zip",ignoreCase = true) && name !in state.existing(folder)
        else -> path != null && path != source && name !in state.existing(folder)
    }

    AlertDialog(onDismissRequest = back,properties = fileDialog,containerColor = SurfaceColor,
        title = { Text(s(change.title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s(R.string.file_workspace,endpoint),style = Label,color = Ink)
                Text(source,style = Mono,color = Ink)
                Text(s(change.description),style = Body,color = Muted)
                if (change == SftpChange.Restrict) {
                    PermissionBits(original, mode) { mode = it }
                    Text(s(R.string.file_mode_change,original.toString(8),mode.toString(8)),style = Mono,color = Ink)
                } else {
                    if (change != SftpChange.Rename && change != SftpChange.Compress)
                        FieldRow(s(R.string.file_destination_folder),folder,onValue = { folder = it })
                    FieldRow(s(R.string.file_name),name,last = true,onValue = { name = it })
                    when {
                        path == null -> Text(s(R.string.file_invalid_destination),color = Red)
                        path == source -> Text(s(R.string.file_choose_new),style = Body,color = Muted)
                        name in state.existing(folder) -> Text(s(R.string.file_exists),style = Body,color = Red)
                        change == SftpChange.Compress && !name.endsWith(".zip",ignoreCase = true) ->
                            Text(s(R.string.file_zip_extension),style = Body,color = Muted)
                        else -> Text(s(R.string.file_destination_path,path),style = Mono,color = Ink)
                    }
                }
            }
        },
        dismissButton = { TextButton(back) { Text(s(R.string.back)) } },
        confirmButton = {
            TextButton({
                if (allowed && state.canReview(owner,file)) {
                    close()
                    when (change) {
                        SftpChange.Restrict -> state.restrict(file,mode)
                        SftpChange.Move, SftpChange.Rename -> state.move(file,folder,name)
                        SftpChange.Copy -> state.copy(DocumentTransfer.Copy(file.folder,file.entry,folder,name))
                        SftpChange.Compress -> state.copy(DocumentTransfer.Compress(file.entry,file.folder,name))
                    }
                }
            },enabled = allowed && !state.busy) { Text(s(R.string.file_confirm)) }
        })
}

@Composable
private fun PermissionBits(original: UInt, mode: UInt, update: (UInt) -> Unit) {
    val names = listOf(R.string.file_owner_account,R.string.file_owner_group,R.string.file_others)
    val labels = listOf(R.string.file_grant_read,R.string.file_grant_write,R.string.file_grant_execute)
    for (index in 0..2) {
        val shift = (2 - index) * 3
        if (original and (7u shl shift) == 0u) continue
        Text(s(names[index]),style = Label,color = Ink)
        for (i in 0..2) {
            val mask = 1u shl (shift + 2 - i)
            if (original and mask == 0u) continue
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = mode and mask != 0u,enabled = mask != 256u,
                    onCheckedChange = { checked -> update(if (checked) mode or mask else mode and mask.inv()) })
                Text(s(labels[i]),style = Body,color = Ink)
            }
        }
    }
}

@Composable
internal fun SftpTextPreview(endpoint: String, preview: TextPreview, close: () -> Unit) {
    AlertDialog(onDismissRequest = close,properties = fileDialog,containerColor = SurfaceColor,
        title = { Text(s(R.string.file_preview)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(s(R.string.file_workspace,endpoint),style = Label,color = Ink)
                Text(childPath(preview.file.folder,preview.file.entry.name),style = Mono,color = Muted)
                Text(preview.text.ifEmpty { s(R.string.file_empty_document) },style = Mono,color = Ink)
            }
        },
        confirmButton = { TextButton(close) { Text(s(R.string.back)) } })
}
