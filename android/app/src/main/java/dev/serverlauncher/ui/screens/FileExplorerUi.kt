package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.serverlauncher.R
import dev.serverlauncher.data.parentFolder
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.Glyph
import dev.serverlauncher.ui.theme.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import uniffi.server_launcher_core.EntryKind
import uniffi.server_launcher_core.RemoteEntry

internal enum class ExplorerAction(val label: Int,val icon: Int) {
    Folder(R.string.file_new_folder,R.drawable.ic_files_folder_plus),
    Upload(R.string.file_upload,R.drawable.ic_files_upload),
    Copy(R.string.explorer_copy,R.drawable.ic_copy),
    Cut(R.string.explorer_cut,R.drawable.ic_files_cut),
    Paste(R.string.explorer_paste,R.drawable.ic_files_paste),
    Rename(R.string.explorer_rename,R.drawable.ic_files_rename),
    Delete(R.string.explorer_delete,R.drawable.ic_files_delete),
    Preview(R.string.file_preview,R.drawable.ic_file_text),
    Compress(R.string.explorer_compress,R.drawable.ic_files_archive),
    Permissions(R.string.explorer_permissions,R.drawable.ic_shield),
}

private val createToolbarActions = listOf(ExplorerAction.Folder,ExplorerAction.Upload)
private val editToolbarActions = listOf(ExplorerAction.Copy,ExplorerAction.Cut,ExplorerAction.Paste,
    ExplorerAction.Rename,ExplorerAction.Delete)
private val toolbarActions = createToolbarActions + editToolbarActions
private val toolbarTarget = 48.dp

internal enum class ExplorerSort(val label: Int) {
    Name(R.string.explorer_by_name), Size(R.string.explorer_by_size), Time(R.string.explorer_by_modified),
}
private val byName = Comparator<RemoteEntry> { first,second ->
    String.CASE_INSENSITIVE_ORDER.compare(first.name,second.name).takeIf { it != 0 }
        ?: first.name.compareTo(second.name)
}

internal fun explorerRows(rows: List<RemoteEntry>,query: String,hidden: Boolean,sort: ExplorerSort,ascending: Boolean): List<RemoteEntry> {
    val order = when (sort) {
        ExplorerSort.Name -> byName
        ExplorerSort.Size -> compareBy<RemoteEntry> { it.size }.then(byName)
        ExplorerSort.Time -> compareBy<RemoteEntry> { it.modified }.then(byName)
    }
    return rows.asSequence().filter { (hidden || !it.name.startsWith('.')) &&
        (query.isEmpty() || it.name.contains(query,ignoreCase = true)) }
        .sortedWith(compareBy<RemoteEntry> { if (it.kind == EntryKind.DIRECTORY) 0 else 1 }
            .then(if (ascending) order else order.reversed())).toList()
}

@Composable
internal fun FileExplorerTabs(selected: Int, transfers: Int, choose: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup(),horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(R.string.file_remote,R.string.phone,R.string.file_transfers).forEachIndexed { index,label ->
            val active = selected == index
            Row(Modifier.weight(1f).clip(CircleShape).background(if (active) Segment else Background)
                .selectable(active,role = Role.Tab) { choose(index) }.heightIn(min = 48.dp)
                .padding(horizontal = 4.dp),horizontalArrangement = Arrangement.spacedBy(5.dp,Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                Text(s(label),Modifier.weight(1f,fill = false),style = Body,color = if (active) Ink else Muted,
                    maxLines = 1,overflow = TextOverflow.Ellipsis)
                if (index == 2 && transfers > 0) {
                    val description = s(R.string.explorer_transfer_count,transfers)
                    Text(transfers.toString(),Modifier.background(Primary,RoundedCornerShape(6.dp))
                        .padding(horizontal = 4.dp).semantics { contentDescription = description },
                        style = Small,color = OnPrimary,maxLines = 1)
                }
            }
        }
    }
}

@Composable
internal fun FileExplorerPath(path: String, home: String?, back: Boolean, forward: Boolean, enabled: Boolean,
                               step: (Boolean) -> Unit, browse: (String) -> Unit) {
    val crumbs = remember(path,home) {
        val provenHome = home?.takeIf { path == it || path.startsWith(it.trimEnd('/') + "/") }
        val bound = provenHome ?: "/"
        generateSequence(path) { current -> if (current == bound) null else parentFolder(current) }
            .take(6).toList().asReversed().map { it to if (it == provenHome) null else it.substringAfterLast('/').ifEmpty { "/" } }
    }
    val scroll = rememberScrollState()
    LaunchedEffect(path,scroll.maxValue) { if (scroll.maxValue != Int.MAX_VALUE) scroll.scrollTo(scroll.maxValue) }
    Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
        IconButton({ step(false) },enabled = enabled && back) {
            Glyph(R.drawable.ic_arrow_left,description = s(R.string.file_previous_folder))
        }
        IconButton({ step(true) },enabled = enabled && forward) {
            Glyph(R.drawable.ic_chevron_right,description = s(R.string.file_next_folder))
        }
        Row(Modifier.weight(1f).horizontalScroll(scroll),verticalAlignment = Alignment.CenterVertically) {
            crumbs.forEachIndexed { index,(target,label) ->
                if (index > 0) Glyph(R.drawable.ic_chevron_right,Dim,16)
                val text = label?.let(::readableOutput) ?: s(R.string.explorer_home)
                if (target == path) Text(text,Modifier.widthIn(max = 160.dp).padding(horizontal = 6.dp),
                    style = Body,color = Ink,maxLines = 1,overflow = TextOverflow.Ellipsis)
                else TextButton({ browse(target) },enabled = enabled,contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Text(text,Modifier.widthIn(max = 136.dp),style = Body,color = if (enabled) Cyan else Dim,
                        maxLines = 1,overflow = TextOverflow.Ellipsis)
                }
            }
        }
        val parent = parentFolder(path)
        IconButton({ parent?.let(browse) },Modifier.size(48.dp),enabled = enabled && parent != null) {
            Box(Modifier.size(32.dp).background(SurfaceColor,RoundedCornerShape(8.dp)),contentAlignment = Alignment.Center) {
                Glyph(R.drawable.ic_files_up,size = 18,description = s(R.string.file_up))
            }
        }
    }
}

@Composable
internal fun FileExplorerToolbar(can: (ExplorerAction) -> Boolean,activate: (ExplorerAction) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(SurfaceColor)) {
        val columns = (maxWidth / toolbarTarget).toInt().coerceIn(1,toolbarActions.size)
        if (columns == toolbarActions.size) ExplorerToolRow(toolbarActions,spread = true,can = can,activate = activate)
        else Column {
            // Keep all editing controls visible without shrinking their touch targets.
            createToolbarActions.chunked(columns).forEach {
                ExplorerToolRow(it,spread = false,can = can,activate = activate)
            }
            editToolbarActions.chunked(columns).forEach {
                ExplorerToolRow(it,spread = true,can = can,activate = activate)
            }
        }
    }
}

@Composable
private fun ExplorerToolRow(actions: List<ExplorerAction>,spread: Boolean,can: (ExplorerAction) -> Boolean,
                            activate: (ExplorerAction) -> Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
        for (action in actions) {
            val enabled = can(action)
            val cell = if (spread) Modifier.weight(1f) else Modifier.width(toolbarTarget)
            IconButton({ activate(action) },enabled = enabled,modifier = cell.heightIn(min = toolbarTarget)) {
                val tint = when {
                    action == ExplorerAction.Delete -> Red.copy(alpha = if (enabled) 1f else .6f)
                    enabled && (action == ExplorerAction.Upload || action == ExplorerAction.Paste) -> Blue
                    enabled -> Muted
                    else -> Dim.copy(alpha = .55f)
                }
                Glyph(action.icon,tint,18,description = s(if (action == ExplorerAction.Delete && !enabled)
                    R.string.explorer_delete_unavailable else action.label))
            }
        }
    }
}

@Composable
internal fun FileExplorerFilters(
    sort: ExplorerSort, ascending: Boolean, hidden: Boolean, grid: Boolean, count: Int?, enabled: Boolean,
    sortBy: (ExplorerSort) -> Unit, reverse: () -> Unit, showHidden: () -> Unit, changeView: () -> Unit,
    select: (() -> Unit)?, selectShown: (() -> Unit)?,
) {
    var expanded by remember { mutableStateOf(false) }
    val open = expanded && enabled && count == null
    LaunchedEffect(enabled,count != null) { if (!enabled || count != null) expanded = false }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { expanded = false }
    BackHandler(enabled = open) { expanded = false }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(SurfaceColor),
        verticalAlignment = Alignment.CenterVertically) {
        if (open) {
            // A focusable popup would de-focus the Files window and invalidate the folder trail.
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).selectableGroup(),
                verticalAlignment = Alignment.CenterVertically) {
                ExplorerSort.entries.forEach { item ->
                    val checked = item == sort
                    Box(Modifier.sizeIn(minWidth = 48.dp,minHeight = 48.dp).selectable(checked,role = Role.RadioButton) {
                        expanded = false
                        sortBy(item)
                    }.padding(horizontal = 8.dp),contentAlignment = Alignment.Center) {
                        Text(s(item.label),style = Body,color = if (checked) Blue else Ink,maxLines = 1)
                    }
                }
            }
            IconButton({ expanded = false; reverse() }) {
                Box(Modifier.rotate(if (ascending) -90f else 90f)) {
                    Glyph(R.drawable.ic_arrow_left,Blue,18,s(if (ascending)
                        R.string.explorer_sort_descending else R.string.explorer_sort_ascending))
                }
            }
            IconButton({ expanded = false }) {
                Glyph(R.drawable.ic_x,Dim,18,s(R.string.explorer_close_sort))
            }
        } else {
            Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
                if (count != null) {
                    Box(Modifier.weight(1f).padding(start = 4.dp)) {
                        TextButton({ selectShown?.invoke() },enabled = enabled && selectShown != null) {
                            Text(s(R.string.explorer_select_shown),style = Body,maxLines = 1,overflow = TextOverflow.Ellipsis)
                        }
                    }
                } else Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ expanded = true },enabled = enabled,contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Text(s(if (ascending) R.string.explorer_ascending else R.string.explorer_descending,s(sort.label)),
                            style = Body,color = Ink)
                        Spacer(Modifier.width(3.dp))
                        Glyph(R.drawable.ic_chevron_down,Dim,14)
                    }
                    TextButton(showHidden,enabled = enabled,contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Glyph(if (hidden) R.drawable.ic_files_visible else R.drawable.ic_files_hidden,Dim,18)
                        Spacer(Modifier.width(5.dp))
                        Text(s(if (hidden) R.string.explorer_hidden_on else R.string.explorer_hidden_off),style = Body,color = Ink)
                    }
                }
                IconButton(changeView,enabled = enabled) {
                    Glyph(if (grid) R.drawable.ic_list else R.drawable.ic_layout_grid,Dim,18,
                        s(if (grid) R.string.explorer_list else R.string.explorer_grid))
                }
                TextButton({ select?.invoke() },enabled = enabled && select != null,
                    contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (count != null) Text(s(R.string.explorer_selected_count,count),style = Small,color = Muted)
                        Text(s(if (count != null) R.string.explorer_done else R.string.explorer_select),style = Body,color = Cyan)
                    }
                }
            }
        }
    }
}

private val folderTones = listOf(Tone.Warn,Tone.Good,Tone.Info)

internal fun explorerArt(entry: RemoteEntry): Pair<Int,Tone> = when (entry.kind) {
    EntryKind.DIRECTORY -> R.drawable.ic_folder to folderTones[entry.name.hashCode().ushr(1) % folderTones.size]
    EntryKind.LINK -> R.drawable.ic_link to Tone.Quiet
    EntryKind.OTHER -> R.drawable.ic_file_text to Tone.Quiet
    EntryKind.FILE -> when (entry.name.substringAfterLast('.', "").lowercase()) {
        "json","toml","kt","rs","js","py","html","css","sh" -> R.drawable.ic_files_code to Tone.Aqua
        "zip","gz","tar","7z" -> R.drawable.ic_files_archive to Tone.Danger
        "md","txt" -> R.drawable.ic_file_text to Tone.Violet
        else -> R.drawable.ic_file_text to Tone.Info
    }
}

@Composable
private fun fileCaption(entry: RemoteEntry): String = when (entry.kind) {
    EntryKind.DIRECTORY -> s(R.string.file_folder)
    EntryKind.LINK -> s(R.string.file_link)
    EntryKind.OTHER -> s(R.string.file_other)
    EntryKind.FILE -> {
        val size = fileSize(entry.size)
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val day = entry.modified?.let { Instant.ofEpochSecond(it.toLong()).atZone(zone).toLocalDate() }
        val date = when (day) {
            null -> null
            today -> s(R.string.explorer_today)
            today.minusDays(1) -> s(R.string.explorer_yesterday)
            else -> day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
        }
        if (date == null) size else "$size · $date"
    }
}

@Composable
internal fun FileExplorerEntries(entries: List<RemoteEntry>,marked: Set<String>,selecting: Boolean,grid: Boolean,enabled: Boolean,
                                 canSelect: Boolean, modifier: Modifier, open: (RemoteEntry) -> Unit, select: (RemoteEntry) -> Unit,
                                 details: (RemoteEntry) -> Unit) {
    val selectLabel = s(R.string.explorer_long_press_select)
    if (entries.isEmpty()) {
        Text(s(R.string.file_empty),modifier.padding(8.dp),style = Body,color = Muted)
    } else if (grid) {
        LazyVerticalGrid(GridCells.Adaptive(136.dp),modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(entries,key = { it.name }) { entry ->
                val (icon,tone) = remember(entry) { explorerArt(entry) }
                val checked = selecting && entry.name in marked
                Card(Modifier.combinedClickable(enabled = enabled,role = Role.Button,
                    onLongClickLabel = selectLabel,onLongClick = if (canSelect) ({ select(entry) }) else null,
                    onClick = { open(entry) })
                    .then(if (selecting) Modifier.semantics { selected = checked } else Modifier),
                    color = if (checked) Secondary else SurfaceColor,radius = 16) {
                    Row(Modifier.fillMaxWidth().padding(start = 12.dp),verticalAlignment = Alignment.CenterVertically) {
                        Glyph(icon,tone.fg,23)
                        Spacer(Modifier.weight(1f))
                        FileEntryTrailing(entry,enabled,selecting,checked,details)
                    }
                    Text(readableOutput(entry.name),Modifier.padding(horizontal = 12.dp),style = Label,color = Ink,
                        maxLines = 1,overflow = TextOverflow.Ellipsis)
                    Text(fileCaption(entry),Modifier.padding(start = 12.dp,end = 12.dp,bottom = 10.dp),
                        style = Small,color = Muted,maxLines = 1,overflow = TextOverflow.Ellipsis)
                }
            }
        }
    } else {
        LazyColumn(modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))) {
            itemsIndexed(entries,key = { _,entry -> entry.name }) { index,entry ->
                val (icon,tone) = remember(entry) { explorerArt(entry) }
                val checked = selecting && entry.name in marked
                Column(Modifier.fillMaxWidth().background(if (checked) Secondary else SurfaceColor)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).combinedClickable(enabled = enabled,role = Role.Button,
                        onLongClickLabel = selectLabel,onLongClick = if (canSelect) ({ select(entry) }) else null,
                        onClick = { open(entry) })
                        .then(if (selecting) Modifier.semantics { selected = checked } else Modifier)
                        .padding(start = 14.dp),horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Glyph(icon,tone.fg,24)
                        Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(readableOutput(entry.name),style = Label,color = Ink,maxLines = 1,overflow = TextOverflow.Ellipsis)
                            Text(fileCaption(entry),style = Body,color = Muted,maxLines = 1,overflow = TextOverflow.Ellipsis)
                        }
                        FileEntryTrailing(entry,enabled,selecting,checked,details)
                    }
                    if (index < entries.lastIndex) Spacer(Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                        .height(1.dp).background(DividerColor.copy(alpha = .55f)))
                }
            }
        }
    }
}

@Composable
private fun FileEntryTrailing(entry: RemoteEntry,enabled: Boolean,selecting: Boolean,checked: Boolean,
                              details: (RemoteEntry) -> Unit) {
    if (selecting) Box(Modifier.size(48.dp),contentAlignment = Alignment.Center) {
        if (checked) Glyph(R.drawable.ic_circle_check,Blue,20)
    } else FileEntryMenu(entry,enabled,details)
}

@Composable
private fun FileEntryMenu(entry: RemoteEntry,enabled: Boolean,details: (RemoteEntry) -> Unit) {
    IconButton({ details(entry) },enabled = enabled) {
        Box(Modifier.rotate(90f)) {
            Glyph(R.drawable.ic_ellipsis,Dim,17,s(R.string.explorer_entry_details,readableOutput(entry.name)))
        }
    }
}

@Composable
internal fun FileExplorerTransfer(task: TransferRow, open: () -> Unit) {
    val finalizingZip = task.finalizingZip
    val progress = task.expected?.takeUnless { it == 0uL || finalizingZip }?.let {
        (task.done.toDouble() / it.toDouble()).toFloat().coerceIn(0f,1f)
    }
    Card(Modifier.padding(top = 8.dp).clickable(role = Role.Button,onClick = open),radius = 14) {
        Row(Modifier.fillMaxWidth().padding(12.dp),horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Glyph(when (task.type) {
                TransferType.Upload -> R.drawable.ic_files_upload
                TransferType.Download -> R.drawable.ic_files_download
                TransferType.Copy -> R.drawable.ic_copy
                TransferType.Compress -> R.drawable.ic_files_archive
            },Blue,20)
            Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
                    val phase = s(if (finalizingZip) R.string.file_compress_finalizing else task.type.progress)
                    Text(s(R.string.explorer_transfer_title,phase,readableOutput(task.name)),
                        Modifier.weight(1f),style = Body,color = Ink,maxLines = 1,overflow = TextOverflow.Ellipsis)
                    if (progress != null) Text(s(R.string.explorer_percent,(progress * 100).toInt()),
                        Modifier.padding(start = 8.dp),style = Body,color = Ink)
                }
                if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth(),color = Blue)
                else LinearProgressIndicator(progress = { progress },modifier = Modifier.fillMaxWidth(),color = Blue)
            }
        }
    }
}
