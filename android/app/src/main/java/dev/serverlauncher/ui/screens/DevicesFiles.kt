package dev.serverlauncher.ui.screens

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*

private class PickedDocument(
    val uri: Uri, val name: String, val length: Long?, val preview: ImageBitmap?, val dimensions: String?,
)

private fun ContentResolver.picked(uri: Uri, image: Boolean): PickedDocument {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    var name: String? = null
    var length: Long? = null
    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
        if (it.moveToFirst()) {
            val title = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val size = it.getColumnIndex(OpenableColumns.SIZE)
            if (title >= 0) name = it.getString(title)
            if (size >= 0 && !it.isNull(size)) length = it.getLong(size).takeIf { bytes -> bytes >= 0 }
        }
    }
    val preview = if (image && (length ?: 0L) <= PICK_LIMIT) {
        val bytes = requireNotNull(openInputStream(uri)).use { it.readPickedBytes() }
        photoPreview(bytes)
    } else null
    return PickedDocument(uri, safeDocumentName(name), length, preview?.first, preview?.second)
}

@Composable
internal fun DeviceFiles(a: Actions) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    val activity = LocalActivity.current as ComponentActivity
    val handoff = remember(activity) { ViewModelProvider(activity)[DeviceHandoff::class.java] }
    var token by rememberSaveable(a.workspace) { mutableStateOf<String?>(null) }
    var document by remember { mutableStateOf<PickedDocument?>(null) }
    var photos by remember { mutableStateOf(emptyList<Uri>()) }
    var selected by remember { mutableIntStateOf(0) }
    var worker by remember { mutableStateOf<Job?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var resumed by remember { mutableStateOf(false) }
    var retired by remember { mutableStateOf(false) }
    val busy = worker != null || token != null
    val access = LocalAccess.current
    val window = activity.window
    DisposableEffect(window) {
        val protected = window.attributes.flags and FLAG_SECURE != 0
        if (!protected) window.addFlags(FLAG_SECURE)
        onDispose { if (!protected) window.clearFlags(FLAG_SECURE) }
    }
    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (a.preferences.appLock && access?.challenge?.current != true) {
            retired = true
            worker?.cancel()
            photos = emptyList()
            document = null
            notice = null
        }
    }

    fun work(copy: Boolean = false, run: suspend () -> Unit) {
        if (worker != null || retired) return
        notice = null
        worker = scope.launch(start = CoroutineStart.LAZY) {
            try { run() }
            catch (e: Exception) {
                if (e is CancellationException) throw e
                notice = if (copy) "Copy incomplete. Check access, storage and the 12 MiB limit."
                    else "Could not open this item. Choose a readable document or a smaller image."
                ActivityLog.record(a.workspace, ActivityKind.Device, ActivityResultCode.Failed)
            } finally { worker = null }
        }
        worker?.start()
    }

    fun pick(uri: Uri, image: Boolean) {
        document = null
        work { document = withContext(Dispatchers.IO) { resolver.picked(uri, image) } }
    }
    fun copy(source: Uri, destination: Uri) = work(copy = true) {
        withContext(Dispatchers.IO) {
            require(destination != source)
            // Read first; provider sizes are hints, not security boundaries.
            val bytes = requireNotNull(resolver.openInputStream(source)).use { it.readPickedBytes() }
            ensureActive()
            requireNotNull(resolver.openOutputStream(destination, "wt")).use { it.write(bytes) }
        }
        notice = "Copy saved."
        ActivityLog.record(a.workspace, ActivityKind.Device)
    }

    // Activity results may arrive before the user returns to an unlocked, visible workspace.
    // Record the URI only. A fresh, resumed screen consumes that approval exactly once.
    val photo = rememberLauncherForActivityResult(PickMultipleVisualMedia(GALLERY_LIMIT)) {
        handoff.receive(token, DevicePick.PHOTO, it)
    }
    val file = rememberLauncherForActivityResult(OpenDocument()) {
        handoff.receive(token, DevicePick.DOCUMENT, listOfNotNull(it))
    }
    val destination = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) {
        handoff.receive(token, DevicePick.COPY, listOfNotNull(it))
    }
    val pending = handoff.current
    LaunchedEffect(token, pending?.id, pending?.result, resumed, retired, a.covered) {
        val id = token ?: return@LaunchedEffect
        if (!resumed || retired || a.covered) return@LaunchedEffect
        if (pending?.id == id && pending.result == null) return@LaunchedEffect
        val request = handoff.consume(id, a.workspace)
        token = null
        val uri = request?.result?.firstOrNull()
        when {
            request == null -> notice = "This request expired or the selection was invalid. Choose up to nine images or one document."
            uri == null -> notice = "Selection cancelled."
            request.kind == DevicePick.COPY -> copy(requireNotNull(request.source), uri)
            else -> {
                val image = request.kind == DevicePick.PHOTO
                photos = if (image) request.result.orEmpty() else emptyList()
                selected = 0
                pick(uri, image)
            }
        }
    }

    fun launch(kind: DevicePick, source: Uri? = null, block: () -> Unit) {
        if (busy || token != null || !resumed || retired || a.covered) return
        val id = handoff.begin(a.workspace, kind, source)
        token = id
        notice = null
        try { block() }
        catch (_: RuntimeException) {
            handoff.clear(id)
            token = null
            notice = "The Android file picker is unavailable."
        }
    }
    Rows {
        ListRow(R.drawable.ic_folder, "Choose a document", "Read only the selected file’s name and size",
            onClick = { launch(DevicePick.DOCUMENT) { file.launch(arrayOf("*/*")) } })
        ListRow(R.drawable.ic_smartphone, "Choose photos", "Up to nine images · tap the preview to zoom",
            onClick = { launch(DevicePick.PHOTO) { photo.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) } })
        ListRow(R.drawable.ic_folder, "Browse a folder", "Open Files and select This phone",
            onClick = { if (!busy && !a.covered) a.go(Page.Files) })
    }
    Spacer(Modifier.height(16.dp))
    if (busy) Text("Working…", style = Body, color = Blue)
    notice?.let { Text(it, style = Body, color = Muted) }
    if (photos.isNotEmpty() || document != null) {
        SectionHeader("Selected on this phone", "Clear") {
            if (!busy) { document = null; photos = emptyList(); notice = null }
        }
        if (photos.size > 1) PhotoPager(selected, photos.size, busy) { index ->
            if (!busy && !a.covered && index in photos.indices) {
                selected = index
                pick(photos[index], true)
            }
        }
    }
    document?.let { item ->
        Card {
            item.preview?.let { SelectedPhoto(it, item.name) }
            ListRow(R.drawable.ic_file_text, item.name,
                listOfNotNull(item.length?.let { Formatter.formatShortFileSize(context, it) }, item.dimensions)
                    .joinToString(" · ").ifEmpty { "Unknown size" })
            if ((item.length ?: 0) <= PICK_LIMIT) ListRow(R.drawable.ic_copy, "Save a copy",
                "Choose a new destination", onClick = { launch(DevicePick.COPY, item.uri) { destination.launch(item.name) } })
        }
        Spacer(Modifier.height(12.dp))
    }
    InfoBanner(Tone.Info, "Only selected items", "Preview and copy are limited to 12 MiB per item. No photo-library permission is needed. Files stay on the phone unless you choose another provider.")
}
