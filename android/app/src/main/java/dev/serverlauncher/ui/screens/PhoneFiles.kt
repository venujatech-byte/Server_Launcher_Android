package dev.serverlauncher.ui.screens

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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

/** Held only by the current Files screen. No persisted grant and no filesystem path conversion. */
internal data class PhoneGrant(val tree: Uri, val trail: PhoneTrail) {
    fun children(resolver: ContentResolver): PhoneListing {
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
        return result
    }
}

@Composable
internal fun PhoneFiles(state: FileWorkspace, preview: Boolean, pick: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val grant = state.phone
    val chooser = rememberLauncherForActivityResult(OpenDocumentTree()) { tree ->
        if (tree != null) try {
            require(tree.scheme == ContentResolver.SCHEME_CONTENT && !tree.authority.isNullOrBlank() &&
                DocumentsContract.isTreeUri(tree))
            state.phone = PhoneGrant(tree,PhoneTrail.root(DocumentsContract.getTreeDocumentId(tree)))
            state.error = 0
        } catch (_: RuntimeException) { state.error = R.string.file_provider_error }
    }
    val choose: () -> Unit = {
        if (!preview && !state.busy) try { chooser.launch(null) }
        catch (_: ActivityNotFoundException) { state.error = R.string.file_pick_failed }
        catch (_: SecurityException) { state.error = R.string.file_provider_error }
    }
    if (grant == null) {
        InfoBanner(Tone.Info,s(R.string.file_phone_grant),s(R.string.file_phone_help),R.drawable.ic_smartphone)
        Spacer(Modifier.height(16.dp))
        if (!preview && !state.busy) BottomActions(s(R.string.file_choose_folder),choose,icon = R.drawable.ic_folder)
        if (state.directory == null) TextButton({ state.tab = 0 }) { Text(s(R.string.file_browse)) }
        else if (!state.busy) TextButton(pick) { Text(s(R.string.file_phone_select)) }
        return
    }
    var query by remember(grant) { mutableStateOf("") }
    var listing by remember(grant) { mutableStateOf<PhoneListing?>(null) }
    var failed by remember(grant) { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(grant,lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            failed = false
            listing = null
            try { listing = runInterruptible(Dispatchers.IO) { grant.children(resolver) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
        }
    }
    val shown = remember(query,listing) { listing?.items()?.filter { it.label.contains(query,true) } }
    SectionHeader(grant.trail.current.label.ifEmpty { s(R.string.file_granted_folder) },s(R.string.file_choose_folder),choose)
    SearchField(query,s(R.string.file_search),{ query = it })
    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween) {
        grant.trail.parent?.let { parent ->
            TextButton({ state.phone = grant.copy(trail = parent) }) { Text(s(R.string.file_up)) }
        }
        TextButton({ state.phone = null }) { Text(s(R.string.file_close_folder)) }
    }
    if (failed) Text(s(R.string.file_provider_error),color = Red,style = Body)
    else if (shown == null) Text(s(R.string.file_busy),color = Muted,style = Body)
    else {
        if (listing?.partial == true) Text(s(R.string.file_phone_partial),color = Orange,style = Body)
        if (state.directory == null) Text(s(R.string.file_ssh_first),color = Muted,style = Body)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (shown.isEmpty()) item { Text(s(R.string.file_empty),style = Body,color = Muted) }
            items(shown,key = { it.id }) { entry ->
                Rows {
                    ListRow(if (entry.directory) R.drawable.ic_folder else R.drawable.ic_file_text,entry.label,
                        if (entry.directory) s(R.string.file_folder) else fileSize(entry.size),
                        if (entry.directory) Tone.Warn else Tone.Info, {
                            val remote = state.directory
                            when {
                                state.busy -> Unit
                                entry.directory -> {
                                    val next = grant.trail.enter(entry)
                                    if (next == null) state.error = R.string.file_invalid else state.phone = grant.copy(trail = next)
                                }
                                remote == null -> state.tab = 0
                                else -> state.reviewUpload(remote.path,listOf(DocumentsContract.buildDocumentUriUsingTree(grant.tree,entry.id)))
                            }
                        })
                }
            }
        }
    }
}
