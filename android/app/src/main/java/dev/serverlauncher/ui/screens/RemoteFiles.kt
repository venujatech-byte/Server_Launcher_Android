package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler

import android.text.format.Formatter
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.*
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.*

internal val fileDialog = DialogProperties(securePolicy = protectedDialogPolicy)

@Composable
internal fun fileSize(size: ULong?): String =
    if (size == null || size > Long.MAX_VALUE.toULong()) s(R.string.file_unknown)
    else Formatter.formatShortFileSize(LocalContext.current, size.toLong())

/** Marks are display-only and disappear when this exact listing visit is retired. */
private class FileMarks {
    class Visit(val directory: RemoteDirectory,val ticket: Long)
    private var visit by mutableStateOf<Visit?>(null)
    private val entries = mutableStateMapOf<String,RemoteEntry>()
    fun activeVisit(directory: RemoteDirectory,ticket: Long) = visit?.takeIf {
        it.directory === directory && it.ticket == ticket
    }
    fun active(directory: RemoteDirectory,ticket: Long) = activeVisit(directory,ticket) != null
    fun count(directory: RemoteDirectory,ticket: Long): Int? = entries.size.takeIf { active(directory,ticket) }
    fun names(directory: RemoteDirectory,ticket: Long): Set<String> =
        if (active(directory,ticket)) entries.keys else emptySet()
    fun single(directory: RemoteDirectory,ticket: Long): RemoteEntry? =
        if (active(directory,ticket)) entries.values.singleOrNull() else null
    fun start(directory: RemoteDirectory,ticket: Long,entry: RemoteEntry? = null) {
        if (!active(directory,ticket)) { clear(); visit = Visit(directory,ticket) }
        if (entry != null) entries[entry.name] = entry
    }
    fun toggle(entry: RemoteEntry) {
        if (entries.remove(entry.name) == null) entries[entry.name] = entry
    }
    fun markShown(shownVisit: Visit,shownRows: List<RemoteEntry>) {
        if (visit !== shownVisit) return
        shownRows.forEach { entries[it.name] = it }
    }
    fun retireOtherTicket(ticket: Long) { if (visit?.ticket != ticket) clear() }
    fun clear() { visit = null; entries.clear() }
}

@Composable
internal fun ColumnScope.RemoteFiles(
    state: FileWorkspace, owner: Session, initial: String, upload: () -> Unit, download: (ReviewedFile) -> Unit,
) {
    val view = LocalView.current
    val trail = remember(state,owner,view) { SftpFolderHistory() }
    var focused by remember(trail) { mutableStateOf(view.hasWindowFocus()) }
    var home by remember(trail) { mutableStateOf<String?>(null) }
    val vault by VaultLease.owners.state.collectAsState()
    val ticket = vault.id
    val marks = remember(trail) { FileMarks() }
    LaunchedEffect(vault) {
        marks.retireOtherTicket(ticket)
        if (!VaultLease.current(ticket)) {
            marks.clear()
            state.clearPreview(owner)
        }
    }
    fun ownsWindow() = focused && view.isAttachedToWindow && view.hasWindowFocus()
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { trail.clear(); marks.clear(); home = null }
    DisposableEffect(trail,view) {
        val tree = view.viewTreeObserver
        val listener = ViewTreeObserver.OnWindowFocusChangeListener {
            focused = it
            if (!it) { trail.clear(); marks.clear() }
        }
        tree.addOnWindowFocusChangeListener(listener)
        focused = view.hasWindowFocus()
        onDispose {
            if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener)
            trail.retire()
            marks.clear()
            state.clearPreview(owner)
        }
    }
    val folder = state.displayedDirectory(owner)
    fun browse(path: String) {
        if (!ownsWindow() || state.displayedDirectory(owner) !== folder) return
        val visit = trail.browse(path,folder?.path) ?: return
        marks.clear()
        if (path.isEmpty()) state.browse(owner,SftpFolderHistory.Visit(visit.path,visit.current) { canonical ->
            visit.finish(canonical).also { if (it == SftpFolderHistory.Result.Listed) home = canonical }
        },::ownsWindow)
        else state.browse(owner,visit,::ownsWindow)
    }
    if (folder == null) {
        if (!state.busy) {
            InfoBanner(Tone.Info,s(R.string.file_home),s(R.string.file_browse_help),R.drawable.ic_folder)
            Spacer(Modifier.height(16.dp))
            state.returnFolder(owner)?.let { hint ->
                val reopen: () -> Unit = {
                    if (ownsWindow()) trail.browse(hint.path, null)?.let { visit ->
                        state.resumeFolder(owner, hint, visit, ::ownsWindow)
                    }
                }
                Rows {
                    ListRow(R.drawable.ic_folder, s(R.string.file_return_folder), readableOutput(hint.path), Tone.Info,
                        onClick = reopen.takeIf { focused })
                }
                Spacer(Modifier.height(12.dp))
            }
            BottomActions(s(R.string.file_browse),{ browse("") },icon = R.drawable.ic_folder,enabled = focused)
            if (initial.startsWith('/')) TextButton({ browse(initial.trimEnd('/').ifEmpty { "/" }) },enabled = focused) {
                Text(s(R.string.start_directory) + ": " + readableOutput(initial))
            }
        }
        return
    }
    val endpoint = state.endpoint ?: return
    var query by remember(owner,folder.path) { mutableStateOf("") }
    var sort by remember(state,owner) { mutableStateOf(ExplorerSort.Name) }
    var ascending by remember(state,owner) { mutableStateOf(true) }
    var hidden by remember(state,owner) { mutableStateOf(false) }
    var grid by remember(state,owner) { mutableStateOf(false) }
    var detail by remember(owner,folder) { mutableStateOf<ReviewedFile?>(null) }
    var change by remember(owner,folder) { mutableStateOf<SftpChange?>(null) }
    var paste by remember(owner,folder) { mutableStateOf<FilePasteReview?>(null) }
    var create by remember(owner,folder) { mutableStateOf(false) }
    val rows = remember(folder,query,sort,ascending,hidden) { explorerRows(folder.entries,query,hidden,sort,ascending) }
    fun liveFolder() = state.directory === folder && state.owns(owner)
    fun inFolder() = liveFolder() && !state.busy
    fun canReview(file: ReviewedFile) = inFolder() && state.canReview(owner,file)
    val shownQuery = query
    val shownHidden = hidden
    fun canSelect() = state.tab == 0 && ownsWindow() && inFolder() && query == shownQuery && hidden == shownHidden &&
        VaultLease.current(ticket) && state.ownsListing(owner)
    fun can(tool: ExplorerAction, file: ReviewedFile?): Boolean {
        if (!inFolder() || !state.ownsListing(owner)) return false
        val entry = file?.entry
        val regular = file != null && entry?.kind == EntryKind.FILE && canReview(file)
        return when (tool) {
            ExplorerAction.Folder, ExplorerAction.Upload -> true
            ExplorerAction.Paste -> state.preparePaste(owner) != null
            ExplorerAction.Delete -> false
            ExplorerAction.Copy -> regular
            ExplorerAction.Cut, ExplorerAction.Rename -> regular && entry?.permissions?.let { it <= 511u } == true
            ExplorerAction.Preview -> regular && VaultLease.current(vault.id) &&
                entry?.size?.let { it <= FILE_BLOCK_SIZE.toULong() } == true
            ExplorerAction.Compress -> regular && entry != null && zipEntryNameAllowed(entry.name) &&
                entry.size?.let { it <= FILE_ZIP_LIMIT } == true
            ExplorerAction.Permissions -> regular && entry?.permissions?.let { canRestrictMode(it,256u) } == true
        }
    }
    fun activate(tool: ExplorerAction,file: ReviewedFile?,modal: (() -> Boolean)? = null) {
        if (!(modal?.invoke() ?: ownsWindow()) || !can(tool,file)) return
        when (tool) {
            ExplorerAction.Folder -> create = true
            ExplorerAction.Upload -> upload()
            ExplorerAction.Paste -> paste = state.preparePaste(owner)
            ExplorerAction.Copy, ExplorerAction.Cut -> if (file != null && state.stagePaste(owner,file,tool == ExplorerAction.Cut)) {
                detail = null
                change = null
                marks.clear()
            }
            ExplorerAction.Preview -> if (file != null && modal != null) {
                state.previewText(owner,file,modal)
            }
            ExplorerAction.Rename, ExplorerAction.Compress, ExplorerAction.Permissions -> if (file != null) {
                detail = file
                change = when (tool) {
                    ExplorerAction.Rename -> SftpChange.Rename
                    ExplorerAction.Compress -> SftpChange.Compress
                    else -> SftpChange.Restrict
                }
            }
            ExplorerAction.Delete -> Unit
        }
    }
    fun see(entry: RemoteEntry) {
        if (state.tab == 0 && !marks.active(folder,ticket) && ownsWindow() && inFolder() && entry in folder.entries) {
            detail = ReviewedFile(folder.path,entry)
            change = null
        }
    }
    val stagedPaste = paste
    val activeDetail = detail
    val reviewedChange = change
    when {
        create -> CreateFolder(endpoint,folder.path,{ create = false }) { name ->
            create = false
            if (inFolder() && state.ownsListing(owner)) state.newFolder(folder.path,name)
        }
        stagedPaste != null -> key(stagedPaste) {
            SftpPasteReview(state,owner,endpoint,stagedPaste,{ paste === stagedPaste }) {
                if (paste === stagedPaste) paste = null
            }
        }
        activeDetail != null && reviewedChange != null ->
            SftpFileReview(state,owner,endpoint,activeDetail,reviewedChange,{ change = null }) {
                change = null; detail = null
            }
        activeDetail != null -> FileDetailsSheet(endpoint,activeDetail,
            { detail === activeDetail && change == null && liveFolder() },{ can(it,activeDetail) },
            { if (detail === activeDetail && change == null) {
                state.clearPreview(owner)
                detail = null
            } },
            { state.preview(owner,activeDetail) },{ state.clearPreview(owner) },
            { tool, foreground -> activate(tool,activeDetail,foreground) },
            activeDetail.entry.kind == EntryKind.FILE && canReview(activeDetail)) {
                if (canReview(activeDetail)) {
                    detail = null
                    download(activeDetail)
                }
            }
    }

    fun step(forward: Boolean) {
        if (ownsWindow() && inFolder() && detail == null && !create && paste == null)
            trail.step(folder.path,forward)?.let { visit ->
                marks.clear()
                state.browse(owner,visit,::ownsWindow)
            }
    }
    val hasPrevious = trail.hasStep(folder.path,false)
    val count = marks.count(folder,ticket).takeIf { canSelect() }
    // Back exits selection before browsing an older folder. Modal review/sort retains first refusal.
    BackHandler(enabled = (count != null || hasPrevious) && activeDetail == null && !create && stagedPaste == null) {
        if (marks.active(folder,ticket)) marks.clear() else step(false)
    }
    SearchField(query,s(R.string.file_search),{
        if (it.length <= 255 && query != it) { marks.clear(); query = it }
    }) {
        IconButton({ browse(folder.path) },enabled = focused && !state.busy) {
            Glyph(R.drawable.ic_refresh_cw,description = s(R.string.refresh))
        }
    }
    FileExplorerPath(folder.path,home,hasPrevious,trail.hasStep(folder.path,true),
        focused && !state.busy,::step,::browse)
    fun selectedFile() = marks.single(folder,ticket)?.let { ReviewedFile(folder.path,it) }
    fun toolbarAllowed(tool: ExplorerAction): Boolean {
        if (state.tab != 0 || !ownsWindow() || (count != null) != marks.active(folder,ticket)) return false
        if (!marks.active(folder,ticket)) return can(tool,null)
        // An existing single-item tool may use exactly one mark, never a prefix of the set.
        return canSelect() && (tool == ExplorerAction.Copy || tool == ExplorerAction.Cut ||
            tool == ExplorerAction.Rename) && selectedFile()?.let { can(tool,it) } == true
    }
    FileExplorerToolbar(::toolbarAllowed) { tool ->
        if (toolbarAllowed(tool)) activate(tool,selectedFile())
    }
    Spacer(Modifier.height(8.dp))
    key(owner,folder.path) {
        val shownVisit = marks.activeVisit(folder,ticket)
        FileExplorerFilters(sort,ascending,hidden,grid,count,focused && !state.busy,
            { option -> if (sort != option) { sort = option; ascending = true } },
            { ascending = !ascending },{ marks.clear(); hidden = !hidden },{ grid = !grid },
            select = if (canSelect()) ({
                if (marks.active(folder,ticket)) marks.clear()
                else if (canSelect()) marks.start(folder,ticket)
            }) else null,
            selectShown = if (shownVisit != null && count != null && count < rows.size) ({
                if (canSelect()) marks.markShown(shownVisit,rows)
            }) else null)
    }
    val clipboard = if (focused && !state.busy) state.preparePaste(owner) else null
    if (clipboard != null) Text(s(if (clipboard.cut) R.string.explorer_cut_hint else R.string.explorer_copied_hint),
        Modifier.padding(top = 5.dp),style = Small,color = Blue)
    if (!state.ownsListing(owner)) Text(s(R.string.explorer_listing_stale),Modifier.padding(top = 5.dp),style = Small,color = Muted)
    if (folder.partial) Text(s(R.string.file_partial),Modifier.padding(6.dp),style = Body,color = Orange)
    Spacer(Modifier.height(8.dp))
    FileExplorerEntries(rows,marks.names(folder,ticket),count != null,grid,focused && !state.busy,
        canSelect(),Modifier.weight(1f),{ entry ->
            if (state.tab == 0 && ownsWindow() && inFolder()) {
                if (marks.active(folder,ticket)) {
                    if (canSelect() && entry in rows) marks.toggle(entry)
                } else if (entry.kind == EntryKind.DIRECTORY) browse(childPath(folder.path,entry.name))
                else see(entry)
            }
        },{ entry ->
            if (canSelect() && entry in rows) marks.start(folder,ticket,entry)
        },::see)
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
