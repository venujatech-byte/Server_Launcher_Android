package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.FileDetailsType
import dev.serverlauncher.data.childPath
import dev.serverlauncher.data.fileDetailsType
import dev.serverlauncher.data.fileModeDisplay
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.BottomActions
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.Glyph
import dev.serverlauncher.ui.kit.protectedDialogPolicy
import dev.serverlauncher.ui.theme.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import uniffi.server_launcher_core.EntryKind
import uniffi.server_launcher_core.RemoteEntry

private val shortcuts = listOf(ExplorerAction.Preview,ExplorerAction.Copy,ExplorerAction.Cut,
    ExplorerAction.Rename,ExplorerAction.Compress,ExplorerAction.Permissions)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileDetailsSheet(
    endpoint: String, file: ReviewedFile, current: () -> Boolean, can: (ExplorerAction) -> Boolean,
    close: () -> Unit, preview: () -> TextPreview?, backFromPreview: () -> Unit,
    action: (ExplorerAction, () -> Boolean) -> Unit, canDownload: Boolean, download: () -> Unit,
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestClose by rememberUpdatedState(close)
    val latestCurrent by rememberUpdatedState(current)
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { latestClose() }
    ModalBottomSheet(onDismissRequest = close,sheetState = sheet, containerColor = SurfaceColor,
        shape = RoundedCornerShape(topStart = 28.dp,topEnd = 28.dp),tonalElevation = 0.dp,
        properties = ModalBottomSheetProperties(securePolicy = protectedDialogPolicy)) {
        val view = LocalView.current
        var focused by remember(view) { mutableStateOf(view.hasWindowFocus()) }
        DisposableEffect(view) {
            val tree = view.viewTreeObserver
            var sawFocus = view.hasWindowFocus()
            focused = sawFocus
            val hear = ViewTreeObserver.OnWindowFocusChangeListener { value ->
                focused = value
                if (value) sawFocus = true else if (sawFocus) latestClose()
            }
            tree.addOnWindowFocusChangeListener(hear)
            onDispose { if (tree.isAlive) tree.removeOnWindowFocusChangeListener(hear) }
        }
        fun active() = latestCurrent() && focused && view.isAttachedToWindow && view.hasWindowFocus() &&
            lifecycle.currentState == Lifecycle.State.RESUMED
        val output = if (active()) preview() else null
        val entry = file.entry
        val (icon,tone) = remember(entry) { explorerArt(entry) }
        val modified = remember(entry.modified) {
            entry.modified?.let { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM,FormatStyle.SHORT)
                .withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(it.toLong())) }
        }

        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = if (maxWidth / 3f >= (88 * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp) 3 else 2
            Column(Modifier.fillMaxWidth().padding(start = 16.dp,end = 16.dp,bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
                    Text(s(if (output == null) R.string.file_info else R.string.file_preview),
                        Modifier.weight(1f).semantics { heading() },style = Title,color = Ink)
                    IconButton(close) { Glyph(R.drawable.ic_x,Ink,22,s(R.string.explorer_close_details)) }
                }
                Column(Modifier.weight(1f,fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp),horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Glyph(icon,tone.fg,40)
                        Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(readableOutput(entry.name),style = type(19,600),color = Ink,maxLines = 2,overflow = TextOverflow.Ellipsis)
                            Text(readableOutput(childPath(file.folder,entry.name)),style = Mono,color = Muted)
                            Text(s(R.string.explorer_remote_location),style = Body,color = Dim)
                        }
                    }
                    if (output != null) {
                        Text(s(R.string.file_workspace,endpoint),style = Label,color = Ink)
                        when (output) {
                            TextPreview.Loading -> Text(s(R.string.file_busy),style = Body,color = Muted)
                            is TextPreview.Content -> Text(output.text.ifEmpty { s(R.string.file_empty_document) },
                                style = Mono,color = Ink)
                            is TextPreview.Failure -> Text(s(output.message),style = Body,color = Red)
                        }
                    } else {
                        FileMetadataFacts(entry,modified)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            shortcuts.chunked(columns).forEach { row ->
                                Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    row.forEach { tool ->
                                        val usable = focused && can(tool)
                                        Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(Secondary)
                                            .clickable(enabled = usable,role = Role.Button) {
                                                if (active() && preview() == null && can(tool)) action(tool,::active)
                                            }.heightIn(min = 65.dp).padding(horizontal = 4.dp,vertical = 8.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(5.dp,Alignment.CenterVertically)) {
                                            Glyph(tool.icon,if (usable) Blue else Dim,22)
                                            Text(s(tool.label),style = Body,color = if (usable) Ink else Dim,textAlign = TextAlign.Center)
                                        }
                                    }
                                }
                            }
                        }
                        val unavailable = s(R.string.explorer_delete_unavailable)
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Tone.Danger.bg)
                            .semantics { contentDescription = unavailable }.clickable(enabled = false,role = Role.Button) {}
                            .heightIn(min = 48.dp).padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Glyph(ExplorerAction.Delete.icon,Red.copy(alpha = .65f),22)
                            Text(s(R.string.explorer_delete),style = Label,color = Red.copy(alpha = .7f))
                            Spacer(Modifier.weight(1f))
                            Text(s(R.string.explorer_action_unavailable),style = Small,color = Muted)
                        }
                    }
                }
                if (output != null) BottomActions(s(R.string.back),backFromPreview,icon = R.drawable.ic_arrow_left)
                else {
                    Text(s(if (canDownload) R.string.file_save_copy else
                        if (entry.kind == EntryKind.DIRECTORY) R.string.explorer_folder_readonly
                        else R.string.file_view_only),style = Body,color = Muted)
                    BottomActions(s(R.string.file_download),{ if (active() && preview() == null && canDownload) download() },
                        icon = R.drawable.ic_files_download,enabled = focused && canDownload)
                }
            }
        }
    }
}

@Composable
internal fun FileMetadataFacts(entry: RemoteEntry,modified: String?) {
    val kind = when (fileDetailsType(entry.kind,entry.name)) {
        FileDetailsType.Regular -> R.string.file_metadata_regular
        FileDetailsType.MarkdownByName -> R.string.file_metadata_markdown
        FileDetailsType.Directory -> R.string.file_metadata_directory
        FileDetailsType.Symlink -> R.string.file_metadata_link
        FileDetailsType.Unspecified -> R.string.file_metadata_other
    }
    val mode = fileModeDisplay(entry.permissions)
    Card(color = Secondary,radius = 14) {
        Column(Modifier.padding(vertical = 8.dp,horizontal = 14.dp),verticalArrangement = Arrangement.spacedBy(3.dp)) {
            FileFact(s(R.string.file_metadata_type),s(kind))
            FileFact(s(R.string.file_size),fileSize(entry.size))
            FileFact(s(R.string.file_owner),"${entry.owner ?: "–"} / ${entry.group ?: "–"}")
            FileFact(s(R.string.file_metadata_permissions),mode?.symbolic ?: s(R.string.file_metadata_unavailable),
                mode?.let { s(R.string.file_metadata_mode,it.octal) })
            FileFact(s(R.string.file_modified),modified ?: "–")
        }
    }
}

@Composable
private fun FileFact(label: String,value: String,detail: String? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),verticalAlignment = Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f),style = Body,color = Muted)
        Column(Modifier.weight(1f),horizontalAlignment = Alignment.End) {
            Text(value,style = if (detail == null) Body else Mono,color = Ink,textAlign = TextAlign.End)
            detail?.let { Text(it,style = Small,color = Muted,textAlign = TextAlign.End) }
        }
    }
}
