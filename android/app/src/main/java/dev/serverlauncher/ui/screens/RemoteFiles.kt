package dev.serverlauncher.ui.screens

import android.text.format.Formatter
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import uniffi.server_launcher_core.*

internal val fileDialog = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

@Composable
internal fun fileSize(size: ULong?): String =
    if (size == null || size > Long.MAX_VALUE.toULong()) s(R.string.file_unknown)
    else Formatter.formatShortFileSize(LocalContext.current, size.toLong())

@Composable
internal fun RemoteFiles(
    state: FileWorkspace, owner: Session, initial: String, upload: () -> Unit, download: (ReviewedFile) -> Unit,
) {
    val view = LocalView.current
    val trail = remember(state,owner,view) { SftpFolderHistory() }
    var focused by remember(trail) { mutableStateOf(view.hasWindowFocus()) }
    fun ownsWindow() = focused && view.isAttachedToWindow && view.hasWindowFocus()
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { trail.clear() }
    DisposableEffect(trail,view) {
        val tree = view.viewTreeObserver
        val listener = ViewTreeObserver.OnWindowFocusChangeListener {
            focused = it
            if (!it) trail.clear()
        }
        tree.addOnWindowFocusChangeListener(listener)
        focused = view.hasWindowFocus()
        onDispose {
            if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener)
            trail.retire()
        }
    }
    val folder = state.directory
    fun browse(path: String) {
        if (ownsWindow() && state.directory === folder)
            trail.browse(path,folder?.path)?.let { state.browse(owner,it,::ownsWindow) }
    }
    if (folder == null) {
        if (!state.busy) {
            InfoBanner(Tone.Info,s(R.string.file_home),s(R.string.file_browse_help),R.drawable.ic_folder)
            Spacer(Modifier.height(16.dp))
            BottomActions(s(R.string.file_browse),{ browse("") },icon = R.drawable.ic_folder,enabled = focused)
            if (initial.startsWith('/')) TextButton({ browse(initial.trimEnd('/').ifEmpty { "/" }) },enabled = focused) {
                Text(s(R.string.start_directory) + ": " + initial)
            }
        }
        return
    }
    var query by remember(folder.path) { mutableStateOf("") }
    var create by remember(folder) { mutableStateOf(false) }
    var selected by remember(folder) { mutableStateOf<RemoteEntry?>(null) }
    val rows = remember(folder,query) {
        if (query.isEmpty()) folder.entries else folder.entries.filter { it.name.contains(query,ignoreCase = true) }
    }
    val endpoint = state.endpoint ?: return
    if (create) CreateFolder(endpoint,folder.path,{ create = false }) { name -> create = false; state.newFolder(folder.path,name) }
    selected?.let { entry ->
        FileDetails(state,endpoint,ReviewedFile(folder.path,entry),{ selected = null }) {
            selected = null
            download(ReviewedFile(folder.path,entry))
        }
    }
    SearchField(query,s(R.string.file_search),{ query = it }) {
        IconButton({ browse(folder.path) },enabled = focused && !state.busy) {
            Glyph(R.drawable.ic_refresh_cw,description = s(R.string.refresh))
        }
    }
    val parent = parentFolder(folder.path)
    fun step(forward: Boolean) {
        if (ownsWindow() && state.directory === folder && selected == null && !create)
            trail.step(folder.path,forward)?.let { state.browse(owner,it,::ownsWindow) }
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        IconButton({ step(false) },enabled = focused && !state.busy && trail.hasStep(folder.path,false)) {
            Glyph(R.drawable.ic_arrow_left,description = s(R.string.file_previous_folder))
        }
        IconButton({ step(true) },enabled = focused && !state.busy && trail.hasStep(folder.path,true)) {
            Glyph(R.drawable.ic_chevron_right,description = s(R.string.file_next_folder))
        }
        Text(folder.path,Modifier.weight(1f).padding(6.dp),style = Mono,color = Muted,maxLines = 2)
        if (parent != null) TextButton({ browse(parent) }, enabled = focused && !state.busy) { Text(s(R.string.file_up)) }
    }
    if (folder.partial) Text(s(R.string.file_partial),Modifier.padding(6.dp),style = Body,color = Orange)
    if (!state.busy) BottomActions(s(R.string.file_upload),upload,s(R.string.file_new_folder),{ create = true },
        icon = R.drawable.ic_arrow_up_right, secondaryIcon = R.drawable.ic_plus)
    Spacer(Modifier.height(8.dp))
    LazyColumn(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (rows.isEmpty()) item { Text(s(R.string.file_empty),Modifier.padding(8.dp),style = Body,color = Muted) }
        items(rows,key = { it.name }) { entry ->
            val directory = entry.kind == EntryKind.DIRECTORY
            val detail = when (entry.kind) {
                EntryKind.DIRECTORY -> s(R.string.file_folder)
                EntryKind.FILE -> fileSize(entry.size)
                EntryKind.LINK -> s(R.string.file_link)
                EntryKind.OTHER -> s(R.string.file_other)
            }
            Rows {
                ListRow(if (directory) R.drawable.ic_folder else R.drawable.ic_file_text, entry.name,detail,
                    if (directory) Tone.Warn else Tone.Info, {
                        if (!state.busy) {
                            if (directory) browse(childPath(folder.path,entry.name))
                            else selected = entry
                        }
                    })
            }
        }
    }
}

@Composable
private fun CreateFolder(endpoint: String, parent: String, cancel: () -> Unit, create: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = cancel, properties = fileDialog, containerColor = SurfaceColor,
        title = { Text(s(R.string.file_new_folder)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(s(R.string.file_target,endpoint),style = Label,color = Ink)
                Text(parent,style = Mono,color = Dim)
                FieldRow(s(R.string.file_name),name,last = true,onValue = { name = it })
                if (name.isNotEmpty() && !validFileName(name)) Text(s(R.string.file_invalid),color = Red)
            }
        },
        dismissButton = { TextButton(cancel) { Text(s(R.string.cancel_run)) } },
        confirmButton = { TextButton({ create(name) },enabled = validFileName(name)) { Text(s(R.string.file_create)) } })
}

@Composable
private fun FileDetails(state: FileWorkspace, endpoint: String, file: ReviewedFile, cancel: () -> Unit, download: () -> Unit) {
    val entry = file.entry
    val folder = file.folder
    val regular = entry.kind == EntryKind.FILE
    var change by remember(file) { mutableStateOf<SftpChange?>(null) }
    change?.let { kind ->
        SftpFileReview(state,endpoint,file,kind,{ change = null },cancel)
        return
    }
    AlertDialog(onDismissRequest = cancel, properties = fileDialog, containerColor = SurfaceColor,
        title = { Text(s(R.string.file_info)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(s(R.string.file_workspace,endpoint),style = Label,color = Ink)
                Text(childPath(folder,entry.name),style = Mono,color = Ink)
                val modified = entry.modified?.let {
                    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault())
                        .format(Instant.ofEpochSecond(it.toLong()))
                }
                KeyValueCard(s(R.string.file_size) to fileSize(entry.size),
                    s(R.string.file_permissions) to (entry.permissions?.toString(8) ?: "–"),
                    s(R.string.file_owner) to (entry.owner?.toString().orEmpty() + " / " + entry.group?.toString().orEmpty()),
                    s(R.string.file_modified) to (modified ?: "–"))
                Text(s(if (regular) R.string.file_save_copy else R.string.file_view_only),style = Body,color = Muted)
                if (regular) {
                    val permissions = entry.permissions
                    if (entry.size?.let { it <= FILE_BLOCK_SIZE.toULong() } == true)
                        TextButton({ cancel(); state.previewText(file) }) { Text(s(R.string.file_preview)) }
                    TextButton({ change = SftpChange.Copy }) { Text(s(R.string.file_copy)) }
                    if (permissions != null && permissions <= 511u) {
                        TextButton({ change = SftpChange.Move }) { Text(s(R.string.file_move)) }
                        if (canRestrictMode(permissions,256u))
                            TextButton({ change = SftpChange.Restrict }) { Text(s(R.string.file_restrict)) }
                    }
                }
            }
        },
        dismissButton = { TextButton(cancel) { Text(s(R.string.back)) } },
        confirmButton = { if (regular) TextButton(download) { Text(s(R.string.file_download)) } })
}
