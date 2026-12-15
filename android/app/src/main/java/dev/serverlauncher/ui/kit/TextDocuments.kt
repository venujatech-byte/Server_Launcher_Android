package dev.serverlauncher.ui.kit

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import dev.serverlauncher.R
import dev.serverlauncher.data.readBoundedUtf8
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private inline fun Context.launchDocument(error: Int, launch: () -> Unit): Boolean = try {
    launch()
    true
} catch (e: RuntimeException) {
    if (e !is ActivityNotFoundException && e !is SecurityException && e !is IllegalStateException) throw e
    Toast.makeText(this, error, Toast.LENGTH_LONG).show()
    false
}

/** Read one document selected in the system picker. Never retain the URI or run its contents. */
@Composable
internal fun rememberTextImport(
    limit: Int,
    types: Array<String>,
    receive: (String) -> Unit
): () -> Unit {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val current by rememberUpdatedState(receive)
    // Never restore permission to consume a late result after recreation or a workspace change.
    var pending by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        val approved = pending
        pending = false
        if (uri == null) return@rememberLauncherForActivityResult
        if (!approved) {
            Toast.makeText(context, R.string.document_read_error, Toast.LENGTH_LONG).show()
            return@rememberLauncherForActivityResult
        }
        reading = true
        scope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                    checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readBoundedUtf8(limit) }
                }
                current(text)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, R.string.document_read_error, Toast.LENGTH_LONG).show()
            } finally {
                reading = false
            }
        }
    }
    return {
        if (!pending && !reading) {
            pending = true
            if (!context.launchDocument(R.string.document_read_error) { picker.launch(types) }) pending = false
        }
    }
}

/** Snapshot the approved export before leaving the app, never a later filter/selection. */
@Composable
internal fun rememberTextExport(mime: String, filename: String): (String) -> Unit {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var approved by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(CreateDocument(mime)) { uri: Uri? ->
        val text = approved
        approved = null
        if (uri != null && text != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(text) }
                }
                Toast.makeText(context, R.string.document_exported, Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, R.string.document_write_error, Toast.LENGTH_LONG).show()
            }
        } else if (uri != null) {
            Toast.makeText(context, R.string.document_write_error, Toast.LENGTH_LONG).show()
        }
    }
    return { text ->
        if (approved == null) {
            approved = text
            if (!context.launchDocument(R.string.document_write_error) { picker.launch(filename) }) approved = null
        }
    }
}
