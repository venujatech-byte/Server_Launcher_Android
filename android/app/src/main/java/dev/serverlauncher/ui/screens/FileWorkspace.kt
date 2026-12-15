package dev.serverlauncher.ui.screens

import android.content.ContentResolver
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.*
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.nav.Actions
import kotlinx.coroutines.*
import uniffi.server_launcher_core.*

internal data class ReviewedFile(val folder: String, val entry: RemoteEntry)
internal data class TransferRow(
    val name: String, val upload: Boolean, val expected: ULong?,
    val done: ULong = 0uL, val status: ActivityResultCode = ActivityResultCode.Started,
)

/** Scoped to this workspace screen. A document picker result never changes the selected host. */
internal class FileWorkspace(
    private val actions: Actions, private val scope: CoroutineScope, private val resolver: ContentResolver,
) {
    private val connection = actions.connection
    // Show the address and account separately: a user-supplied nickname is not a trust boundary.
    val endpoint = connection?.host?.config?.let {
        val account = it.user.map { c ->
            if (c.category == CharCategory.FORMAT || c.isISOControl()) "U+" + c.code.toString(16) else c.toString()
        }.joinToString("")
        endpointLabel(it.address, it.port.toInt()) + " · " + account
    }
    private var pending: Job? = null
    var tab by mutableIntStateOf(if (connection == null) 1 else 0)
    var directory by mutableStateOf<RemoteDirectory?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableIntStateOf(0)
    var transfer by mutableStateOf<TransferRow?>(null)
        private set
    var history by mutableStateOf<List<TransferRow>>(emptyList())
        private set
    var receive by mutableStateOf<ReviewedFile?>(null)
    var phone by mutableStateOf<PhoneGrant?>(null)
    var uploadFolder by mutableStateOf<String?>(null)
    var review by mutableStateOf<DocumentTransfer.Upload?>(null)

    fun clearHistory() { history = emptyList() }
    fun cancel() { pending?.cancel() }

    fun onStop() {
        cancel()
        review = null
        if (connection?.host?.config?.unlock == true) {
            directory = null
            transfer = null
            history = emptyList()
        }
    }

    private fun failure(e: Exception): Int = when (e) {
        is RemoteException -> e.messageId()
        is RemoteFileException.Invalid -> R.string.file_invalid
        is RemoteFileException.Missing -> R.string.file_missing
        is RemoteFileException.Permission -> R.string.permission_denied
        is RemoteFileException.Exists -> R.string.file_exists
        is RemoteFileException.Changed -> R.string.file_changed
        is RemoteFileException.TimedOut -> R.string.file_timeout
        is RemoteFileException.Unavailable, is IllegalStateException -> R.string.file_unavailable
        is RemoteFileException.Failed -> R.string.file_incomplete
        else -> R.string.file_provider_error
    }

    fun reviewUpload(folder: String, uri: Uri) {
        if (busy || !scope.isActive || actions.preview) return
        pending = scope.launch {
            busy = true
            error = 0
            try {
                val doc = resolver.describeDocument(uri)
                review = DocumentTransfer.Upload(folder, doc.displayName, doc)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = failure(e) }
            finally { busy = false }
        }
    }

    fun browse(path: String) = runRemote { session ->
        directory = session.listRemoteDirectory(path)
    }

    fun newFolder(parent: String, name: String) = runRemote { session ->
        session.createRemoteFolder(parent, name)
        directory = session.listRemoteDirectory(parent)
    }

    fun copy(request: DocumentTransfer) = runRemote(request) { session ->
        var last = 0L
        val total = request.copyDocument(resolver, session) { done ->
            val now = SystemClock.elapsedRealtime()
            if (now - last >= 100 || done == request.expected) {
                last = now
                withContext(Dispatchers.Main.immediate) { transfer = transfer?.copy(done = done) }
            }
        }
        transfer = transfer?.copy(done = total)
    }

    private fun runRemote(request: DocumentTransfer? = null, operation: suspend (Session) -> Unit) {
        val conn = connection ?: return
        if (busy || !scope.isActive || actions.preview) return
        val needsUnlock = conn.host.config?.unlock == true && conn.session?.connected() != true
        val start: () -> Unit = start@{
            if (busy || !scope.isActive) return@start
            pending = scope.launch {
                busy = true
                error = 0
                var status = ActivityResultCode.Failed
                if (request != null) {
                    tab = 2
                    transfer = TransferRow(request.name, request is DocumentTransfer.Upload, request.expected)
                    ActivityLog.record(actions.workspace, ActivityKind.Transfer, ActivityResultCode.Started)
                }
                try {
                    conn.load(unlocked = needsUnlock)
                    val session = conn.session
                    if (session == null) error = conn.error.takeIf { it != 0 } ?: R.string.trust_needed
                    else {
                        operation(session)
                        status = ActivityResultCode.Success
                    }
                } catch (e: CancellationException) {
                    status = ActivityResultCode.Cancelled
                    throw e
                } catch (e: Exception) {
                    error = failure(e)
                } finally {
                    transfer?.let {
                        history = listOf(it.copy(status = status)) + history.take(19)
                    }
                    if (request != null) ActivityLog.record(actions.workspace, ActivityKind.Transfer, status)
                    transfer = null
                    busy = false
                }
            }
        }
        if (needsUnlock) actions.unlock(start) else start()
    }
}
