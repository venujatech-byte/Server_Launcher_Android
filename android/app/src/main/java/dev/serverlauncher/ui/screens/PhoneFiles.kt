package dev.serverlauncher.ui.screens

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import uniffi.server_launcher_core.RemoteDirectory
import uniffi.server_launcher_core.Session

/** Held only by the current Files screen. No persisted grant and no filesystem path conversion. */
internal data class PhoneGrant(val tree: Uri, val trail: PhoneTrail) {
    fun file(entry: PhoneItem): Uri? {
        if (entry.directory || !trail.accepts(entry.id)) return null
        return DocumentsContract.buildDocumentUriUsingTree(tree,entry.id).takeIf(::validGrantUri)
    }

    fun children(resolver: ContentResolver): Pair<List<PhoneItem>,Boolean> {
        val childUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree,trail.current.id)
        val projection = arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS,Document.COLUMN_SIZE)
        val result = PhoneListing(trail)
        checkNotNull(resolver.query(childUri,projection,null,null,null)).use { cursor ->
            val columns = projection.map { cursor.getColumnIndexOrThrow(it) }
            while (cursor.moveToNext()) {
                val more = result.append(
                    cursor.getString(columns[0]),cursor.getString(columns[1]),
                    cursor.getString(columns[2]) == Document.MIME_TYPE_DIR,
                    cursor.getInt(columns[3]) and Document.FLAG_VIRTUAL_DOCUMENT != 0,
                    if (cursor.isNull(columns[4])) null else cursor.getLong(columns[4]))
                if (!more) break
            }
        }
        // Sort on the provider thread once; only retain the resulting rows, not the ID map.
        return result.items() to result.partial
    }
}

private class PhoneSelection(
    val item: PhoneItem, val uri: Uri, val owner: Session?, val remote: RemoteDirectory?,
)

@Composable
internal fun PhoneFiles(
    state: FileWorkspace, preview: Boolean, session: Session?, chooserPending: Boolean,
    pick: () -> Unit, choose: () -> Unit, deviceFiles: () -> Unit,
) {
    val resolver = LocalContext.current.contentResolver
    val grant = state.phone
    if (grant == null) {
        InfoBanner(Tone.Info,s(R.string.file_phone_grant),s(R.string.file_phone_help),R.drawable.ic_smartphone)
        Spacer(Modifier.height(16.dp))
        if (!preview && !state.busy) BottomActions(s(R.string.file_choose_folder),choose,icon = R.drawable.ic_folder)
        if (!preview) TextButton(deviceFiles) { Text(s(R.string.file_device_preview)) }
        if (state.directory == null) TextButton({ state.tab = 0 }) { Text(s(R.string.file_browse)) }
        else if (!state.busy) TextButton(pick) { Text(s(R.string.file_phone_select)) }
        return
    }
    var query by remember(grant) { mutableStateOf("") }
    var selection by remember(grant) { mutableStateOf<PhoneSelection?>(null) }
    var listing by remember(grant) { mutableStateOf<Pair<List<PhoneItem>,Boolean>?>(null) }
    var failed by remember(grant) { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = LocalView.current
    val choosing by rememberUpdatedState(chooserPending)
    val hasParent = remember(grant) { grant.trail.parent != null }
    fun canNavigate() = !choosing && view.isAttachedToWindow && view.hasWindowFocus() && state.ownsPhoneGrant(grant)
    fun goUp() {
        if (canNavigate() && selection == null) state.moveToPhoneParent(grant)
    }
    BackHandler(enabled = selection != null || hasParent) {
        if (canNavigate()) {
            if (selection != null) selection = null
            else goUp()
        }
    }
    LaunchedEffect(grant,lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            failed = false
            listing = null
            try { listing = runInterruptible(Dispatchers.IO) { grant.children(resolver) } }
            catch (e: CancellationException) { throw e }
            catch (_: SecurityException) {
                // A refused grant must not be queried again on resume.
                if (state.phone === grant) {
                    state.phone = null
                    if (state.tab == 1) state.error = R.string.file_phone_denied
                }
            }
            catch (_: Exception) { failed = true }
        }
    }
    val shown = remember(query,listing) {
        listing?.first?.let { rows -> if (query.isEmpty()) rows else rows.filter { it.label.contains(query,true) } }
    }
    selection?.let { chosen ->
        fun current() = selection === chosen && state.ownsPhoneGrant(grant) &&
            listing?.first?.any { it === chosen.item } == true
        fun mayUpload() = current() && chosen.remote != null && state.directory === chosen.remote &&
            chosen.owner?.let(state::owns) == true
        val upload: (() -> Unit)? = if (mayUpload()) ({
            if (mayUpload()) {
                selection = null
                state.reviewUpload(requireNotNull(chosen.remote).path,listOf(chosen.uri))
            }
        }) else null
        PhoneFileReview(chosen.item,chosen.uri,::current,upload,
            { if (selection === chosen) selection = null },{ state.error = it })
    }
    SectionHeader(grant.trail.current.label.ifEmpty { s(R.string.file_granted_folder) },s(R.string.file_choose_folder),choose)
    SearchField(query,s(R.string.file_search),{ query = it })
    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween) {
        if (hasParent) TextButton(::goUp,enabled = !choosing && !state.busy) { Text(s(R.string.file_up)) }
        TextButton({ if (canNavigate() && selection == null) state.phone = null },enabled = !choosing && !state.busy) {
            Text(s(R.string.file_close_folder))
        }
    }
    if (failed) Text(s(R.string.file_provider_error),color = Red,style = Body)
    else if (shown == null) Text(s(R.string.file_busy),color = Muted,style = Body)
    else {
        if (listing?.second == true) Text(s(R.string.file_phone_partial),color = Orange,style = Body)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (shown.isEmpty()) item { Text(s(R.string.file_empty),style = Body,color = Muted) }
            items(shown,key = { it.id }) { entry ->
                Rows {
                    ListRow(if (entry.directory) R.drawable.ic_folder else R.drawable.ic_file_text,entry.label,
                        if (entry.directory) s(R.string.file_folder) else fileSize(entry.size),
                        if (entry.directory) Tone.Warn else Tone.Info, {
                            if (!state.ownsPhoneGrant(grant)) return@ListRow
                            if (entry.directory) {
                                val next = grant.trail.enter(entry)
                                if (next == null) state.error = R.string.file_invalid else state.phone = grant.copy(trail = next)
                            } else {
                                val uri = grant.file(entry)
                                if (uri == null) state.error = R.string.file_invalid else {
                                    val owner = session?.takeIf(state::owns)
                                    state.error = 0
                                    selection = PhoneSelection(entry,uri,owner,state.directory.takeIf { owner != null })
                                }
                            }
                        })
                }
            }
        }
    }
}
