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
internal sealed interface TextPreview {
    data object Loading : TextPreview
    class Content(val text: String) : TextPreview
    class Failure(val message: Int) : TextPreview
}
internal enum class TransferType(val label: Int, val progress: Int, val icon: Int) {
    Upload(R.string.file_upload,R.string.file_sending,R.drawable.ic_arrow_up_right),
    Download(R.string.file_download,R.string.file_receiving,R.drawable.ic_smartphone),
    Copy(R.string.file_copy,R.string.file_copying,R.drawable.ic_copy),
    Compress(R.string.file_compress_single,R.string.file_compressing,R.drawable.ic_file_text),
}
internal data class TransferRow(
    val name: String, val type: TransferType, val expected: ULong?,
    val done: ULong = 0uL, val status: ActivityResultCode = ActivityResultCode.Started,
    val speed: ULong? = null, val skipped: Boolean = false, val stopRequested: Boolean = false,
    // Progress copies belong to one item; a same-name successor gets a new identity.
    val item: Any = Any(),
) {
    val activeDisplay get() = measuredTransferCard(done,expected,type == TransferType.Compress,stopRequested)
}

private fun DocumentTransfer.row() = TransferRow(if (this is DocumentTransfer.Download) destination.displayName else name,when (this) {
    is DocumentTransfer.Upload -> TransferType.Upload
    is DocumentTransfer.Download -> TransferType.Download
    is DocumentTransfer.Copy -> TransferType.Copy
    is DocumentTransfer.Compress -> TransferType.Compress
},expected)

/** In-app reference only: never Android's clipboard, URI grants, file bytes, or persisted state. */
internal class FilePasteReview(
    val file: ReviewedFile, val folder: String, val cut: Boolean,
    internal val owner: Session, internal val source: Any, internal val directory: RemoteDirectory,
    internal val ticket: Long,
) {
    override fun toString() = "FilePasteReview"
}

/** Temporary document selection; after binding it belongs to exactly one verified session. */
internal class FileDocumentReview<T : Any>(val request: T, internal val ticket: Long, owner: Session?) {
    internal var owner by mutableStateOf(owner)
}

/** Scoped to this workspace screen. A document picker result never changes the selected host. */
internal class FileWorkspace(
    private val actions: Actions, private val scope: CoroutineScope, private val resolver: ContentResolver,
    startOnPhone: Boolean = false, private val transferVisible: () -> Boolean = { false },
    private val foreground: () -> Boolean = { true },
) {
    private val connection = actions.connection
    private val route = FileScope.current(actions)
    private fun ownsRoute(owner: Session) = !retired && scope.isActive && !actions.preview &&
        actions.verifiedSession === owner && FileScope.current(actions) == route
    fun owns(owner: Session) = foreground() && ownsRoute(owner)
    val endpoint = connection?.host?.config?.let { accountEndpoint(it.address,it.port.toInt(),it.user) }
    private var pending: Job? = null
    private var retired = false
    private class FileClip(val owner: Session, val file: ReviewedFile, val cut: Boolean)
    private var fileClipboard by mutableStateOf<FileClip?>(null)
    var tab by mutableIntStateOf(if (startOnPhone || connection == null) 1 else 0)
    private var listingOwner by mutableStateOf<Session?>(null)
    private var listingTicket: Long? = null
    private var folderReturn by mutableStateOf<RemoteFolderReturn<FileScope>?>(null)
    var directory by mutableStateOf<RemoteDirectory?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableIntStateOf(0)
    private class PreviewRequest(val owner: Session, val listing: RemoteDirectory, val file: ReviewedFile,
                                 val ticket: Long, val focused: () -> Boolean) {
        var output: TextPreview by mutableStateOf(TextPreview.Loading)
    }
    private var previewRequest by mutableStateOf<PreviewRequest?>(null)
    private class MutationReceipt(val owner: Session, val ticket: Long) {
        var acknowledged = false
        var message by mutableIntStateOf(0)
    }
    private var mutationNotice by mutableStateOf<MutationReceipt?>(null)
    private var transferNotice by mutableIntStateOf(0)
    val notice get() = mutationNotice?.takeIf(::ownsMutation)?.message ?: transferNotice

    private fun ownsMutation(receipt: MutationReceipt) = VaultLease.current(receipt.ticket) && owns(receipt.owner)

    private fun reportMutation(receipt: MutationReceipt, message: Int): Boolean {
        if (!ownsMutation(receipt)) return false
        receipt.message = message
        mutationNotice = receipt
        return true
    }
    private fun clearNotices() {
        mutationNotice = null
        transferNotice = 0
    }
    var transfer by mutableStateOf<TransferRow?>(null)
        private set
    var waiting by mutableStateOf<List<TransferRow>>(emptyList())
        private set
    var history by mutableStateOf<List<TransferRow>>(emptyList())
        private set
    var downloadReview by mutableStateOf<FileDocumentReview<DocumentTransfer.Download>?>(null)
        private set
    var uploadReview by mutableStateOf<FileDocumentReview<List<DocumentTransfer.Upload>>?>(null)
        private set
    var phone by mutableStateOf<PhoneGrant?>(null)
    private var documentRevision = Any()

    fun clearDocumentReviews() {
        documentRevision = Any()
        downloadReview = null
        uploadReview = null
    }

    fun clearDocumentReview(review: FileDocumentReview<*>) {
        if (downloadReview === review) downloadReview = null
        if (uploadReview === review) uploadReview = null
    }

    fun bindDocumentReview() {
        // A saved-login picker can return before reconnection. Bind that selection only once.
        val review = uploadReview ?: downloadReview ?: return
        val owner = actions.verifiedSession?.takeIf(::owns)
        val bound = review.owner
        if (!VaultLease.current(review.ticket) || (bound != null && bound !== owner)) {
            clearDocumentReview(review)
        } else if (bound == null && owner != null) {
            review.owner = owner
        }
    }

    fun showsDocumentReview(review: FileDocumentReview<*>, owner: Session) =
        (downloadReview === review || uploadReview === review) && review.owner === owner &&
            VaultLease.current(review.ticket) && owns(owner)

    private fun canReadDocumentChoice() =
        !retired && !busy && scope.isActive && !actions.preview && foreground() && FileScope.current(actions) == route

    private fun documentChoiceCurrent(revision: Any, owner: Session?, ticket: Long) =
        documentRevision === revision && !retired && scope.isActive && !actions.preview && foreground() &&
            FileScope.current(actions) == route && VaultLease.owners.state.value.id == ticket &&
            (owner == null || owns(owner))

    fun ownsPhoneGrant(grant: PhoneGrant) = phone === grant && tab == 1 && !busy &&
        !retired && scope.isActive && !actions.preview && foreground() && FileScope.current(actions) == route

    fun moveToPhoneParent(grant: PhoneGrant) {
        if (!ownsPhoneGrant(grant)) return
        val parent = grant.trail.parent ?: return
        // Reuse only the current document tree and its proven parent ID.
        phone = grant.copy(trail = parent)
    }

    fun clearHistory() { history = emptyList() }

    fun clearFileClipboard() { fileClipboard = null }

    fun ownsListing(owner: Session): Boolean = listingOwner === owner && directory != null && owns(owner)

    fun canReview(owner: Session, file: ReviewedFile): Boolean {
        val current = directory ?: return false
        return ownsListing(owner) && tab == 0 && !busy && current.path == file.folder &&
            file.entry.kind == EntryKind.FILE && file.entry in current.entries
    }

    fun stagePaste(owner: Session, file: ReviewedFile, cut: Boolean): Boolean {
        if (!canReview(owner,file) || (cut && file.entry.permissions?.let { it <= 511u } != true)) return false
        fileClipboard = FileClip(owner,ReviewedFile(file.folder,file.entry.copy()),cut)
        return true
    }

    fun preparePaste(owner: Session): FilePasteReview? {
        val clip = fileClipboard ?: return null
        val target = directory ?: return null
        val ticket = VaultLease.owners.state.value.id
        if (!VaultLease.current(ticket) || !ownsListing(owner) || clip.owner !== owner || tab != 0 || busy) return null
        return FilePasteReview(clip.file,target.path,clip.cut,owner,clip,target,ticket)
    }

    fun canApprovePaste(owner: Session, review: FilePasteReview, name: String): Boolean =
        !busy && tab == 0 && VaultLease.current(review.ticket) &&
            ownsListing(owner) && review.owner === owner && fileClipboard === review.source &&
            directory === review.directory && validDestination(review.folder,name) &&
            (review.folder != review.file.folder || name != review.file.entry.name) && name !in existing(review.folder)

    fun approvePaste(owner: Session, review: FilePasteReview, name: String): Boolean {
        if (!canApprovePaste(owner,review,name)) return false
        val file = review.file
        clearFileClipboard() // Eat the one-shot review before a possibly ambiguous network write.
        if (review.cut) move(file,review.folder,name)
        else copy(DocumentTransfer.Copy(file.folder,file.entry,review.folder,name))
        return true
    }
    fun cancel() {
        val running = pending?.takeIf { it.isActive } ?: return
        transfer?.let { transfer = it.copy(stopRequested = true) }
        running.cancel()
    }

    fun cancelTransfer(shown: TransferRow) {
        if (!retired && tab == 2 && transfer?.let { it.item === shown.item && !it.stopRequested } == true) cancel()
    }
    private fun unlockedTicket() = VaultLease.owners.state.value.id.takeIf(VaultLease::current)

    private fun canKeepFolder() = !retired && !actions.preview && route.unlock == false &&
        route.login == SshReauth.Saved && !actions.preferences.requiresLock && FileScope.current(actions) == route

    fun displayedDirectory(owner: Session) = directory.takeIf { listingOwner === owner }

    fun returnFolder(owner: Session): RemoteFolderReturn<FileScope>? = folderReturn?.takeIf {
        tab == 0 && !busy && displayedDirectory(owner) == null && owns(owner) && canKeepFolder() &&
            it.matches(route,unlockedTicket(),protectedRoute = false)
    }

    fun clearFolderReturn() { folderReturn = null }

    private fun clearListing() {
        directory = null
        listingOwner = null
        listingTicket = null
    }

    fun dispose() { retired = true; phone = null; onStop(rememberLocation = false) }

    fun onStop(rememberLocation: Boolean = true) {
        folderReturn = folderHintAfterStop(folderReturn,directory?.path,listingTicket.takeIf { listingOwner != null },
            route,unlockedTicket(),mayRemember = rememberLocation && canKeepFolder())
        clearListing()
        clearFileClipboard()
        cancel()
        clearPreview()
        clearDocumentReviews()
        if (connection?.host?.config?.unlock == true) {
            transfer = null
            waiting = emptyList()
            history = emptyList()
        }
    }

    private fun failure(e: Exception): Int = when (e) {
        is RemoteException -> e.messageId()
        is RemoteFileException.Invalid -> R.string.file_invalid
        is RemoteFileException.Missing -> R.string.file_missing
        is RemoteFileException.Permission -> R.string.permission_denied
        is RemoteFileException.Exists -> R.string.file_exists
        is RemoteFileException.Protected -> R.string.file_protected
        is RemoteFileException.NotText -> R.string.file_not_text
        is RemoteFileException.Changed -> R.string.file_changed
        is RemoteFileException.TimedOut -> R.string.file_timeout
        is RemoteFileException.Unavailable, is IllegalStateException -> R.string.file_unavailable
        is RemoteFileException.Failed -> R.string.file_incomplete
        else -> R.string.file_provider_error
    }

    fun returned(reviewChoice: () -> Unit) {
        if (connection == null || retired || busy || !scope.isActive || actions.preview ||
            FileScope.current(actions) != route) return
        if (route.login != SshReauth.Saved || route.unlock == true) {
            // A manual sign-in or protected host unlock already preceded ticket consumption.
            if (actions.verifiedSession?.let(::owns) == true) reviewChoice()
            return
        }
        // The picker has already retired only its original lease, if that lease was still live.
        tab = 0
        reviewChoice()
    }

    fun reviewDownload(file: ReviewedFile, uri: Uri) {
        if (!canReadDocumentChoice()) return
        clearDocumentReviews()
        val revision = documentRevision
        val owner = actions.verifiedSession
        val ticket = VaultLease.owners.state.value.id
        pending = scope.launch {
            busy = true
            error = 0
            clearNotices()
            try {
                val target = resolver.describeDocument(uri)
                ensureActive()
                if (!documentChoiceCurrent(revision,owner,ticket)) return@launch
                if (target.size != null && target.size != 0uL) error = R.string.file_exists
                else downloadReview = FileDocumentReview(DocumentTransfer.Download(file.folder,file.entry,target),ticket,owner)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (documentChoiceCurrent(revision,owner,ticket)) error = failure(e) }
            finally { busy = false }
        }
    }

    fun reviewUpload(folder: String, uris: List<Uri>) {
        if (!canReadDocumentChoice()) return
        if (uris.size !in 1..MAX_BATCH_FILES || uris.distinct().size != uris.size) {
            error = R.string.file_batch_limit
            return
        }
        clearDocumentReviews()
        val revision = documentRevision
        val owner = actions.verifiedSession
        val ticket = VaultLease.owners.state.value.id
        pending = scope.launch {
            busy = true
            error = 0
            clearNotices()
            try {
                val requests = uris.map { uri ->
                    ensureActive()
                    val doc = resolver.describeDocument(uri)
                    DocumentTransfer.Upload(folder, doc.displayName, doc)
                }
                ensureActive()
                if (documentChoiceCurrent(revision,owner,ticket)) uploadReview = FileDocumentReview(requests,ticket,owner)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (documentChoiceCurrent(revision,owner,ticket)) error = failure(e) }
            finally { busy = false }
        }
    }

    fun resumeFolder(owner: Session, hint: RemoteFolderReturn<FileScope>, visit: SftpFolderHistory.Visit,
                     ownsWindow: () -> Boolean) {
        if (!ownsWindow() || returnFolder(owner) !== hint || visit.path != hint.path || !visit.current()) return
        clearFolderReturn()
        browse(owner, visit, ownsWindow, returning = hint)
    }

    fun browse(owner: Session, visit: SftpFolderHistory.Visit, ownsWindow: () -> Boolean) =
        browse(owner, visit, ownsWindow, returning = null)

    private fun browse(owner: Session, visit: SftpFolderHistory.Visit, ownsWindow: () -> Boolean,
                       returning: RemoteFolderReturn<FileScope>?) {
        val ticket = unlockedTicket()
        fun current() = ownsWindow() && visit.current() && owns(owner) &&
            (returning == null || tab == 0 && canKeepFolder() && returning.matches(route,unlockedTicket(),protectedRoute = false))
        if (!current()) return
        clearFolderReturn()
        runRemote { session ->
            if (session !== owner || !current()) return@runRemote
            val fresh = try {
                if (returning == null) session.listRemoteDirectory(visit.path)
                else session.reopenRemoteDirectory(visit.path)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (current()) throw e
                return@runRemote
            }
            currentCoroutineContext().ensureActive()
            if (!current()) return@runRemote
            if (returning != null && fresh.path != visit.path) throw RemoteFileException.Changed()
            when (visit.finish(fresh.path)) {
                SftpFolderHistory.Result.Listed -> {
                    listingOwner = session
                    listingTicket = ticket?.takeIf(VaultLease::current)
                    directory = fresh
                }
                SftpFolderHistory.Result.Changed -> throw RemoteFileException.Changed()
                SftpFolderHistory.Result.Stale -> Unit
            }
        }
    }

    fun newFolder(parent: String, name: String) = mutate(parent) { session ->
        session.createRemoteFolder(parent, name)
    }

    private fun currentPreview(request: PreviewRequest): Boolean =
        previewRequest === request && request.listing === directory && tab == 0 &&
            VaultLease.current(request.ticket) && ownsListing(request.owner) && request.focused()

    fun clearPreview(owner: Session? = null) {
        val current = previewRequest ?: return
        if (owner == null || current.owner === owner) previewRequest = null
    }

    fun preview(owner: Session, file: ReviewedFile): TextPreview? =
        previewRequest?.takeIf { it.owner === owner && it.file == file && currentPreview(it) }?.output

    fun previewText(owner: Session, file: ReviewedFile, focused: () -> Boolean) {
        val listing = directory ?: return
        val ticket = VaultLease.owners.state.value.id
        if (previewRequest != null || !VaultLease.current(ticket) || !focused() || !canReview(owner,file)) return
        // This exact immutable listing and one-use request are the read-only approval.
        val request = PreviewRequest(owner,listing,ReviewedFile(file.folder,file.entry.copy()),ticket,focused)
        previewRequest = request
        runRemote { session ->
            try {
                if (session !== owner || !currentPreview(request)) return@runRemote
                val text = session.previewRemoteText(request.file.folder,request.file.entry)
                currentCoroutineContext().ensureActive()
                if (currentPreview(request)) request.output = TextPreview.Content(text)
            } catch (e: CancellationException) {
                if (previewRequest === request) clearPreview(owner)
                throw e
            } catch (e: Exception) {
                if (currentPreview(request)) request.output = TextPreview.Failure(failure(e))
            } finally {
                if (previewRequest === request && !currentPreview(request)) clearPreview(owner)
            }
        }
    }

    fun move(file: ReviewedFile, destination: String, name: String) = mutate(destination) { session ->
        session.moveRemoteFile(file.folder,file.entry,destination,name)
    }

    fun restrict(file: ReviewedFile, mode: UInt) = mutate(file.folder) { session ->
        session.restrictRemotePermissions(file.folder,file.entry,mode)
    }

    private fun mutate(path: String, operation: suspend (Session) -> Unit) {
        val owner = actions.verifiedSession ?: return
        val receipt = MutationReceipt(owner,VaultLease.owners.state.value.id)
        runRemote(log = true,mutation = receipt) { session ->
            operation(session)
            receipt.acknowledged = true
            currentCoroutineContext().ensureActive()
            refreshAfterChange(session,path,receipt)
        }
    }

    private suspend fun refreshAfterChange(session: Session, path: String, mutation: MutationReceipt? = null) {
        // A failed directory refresh must never invite the user to repeat an acknowledged mutation.
        fun currentMutation() = mutation == null || mutation.owner === session && ownsMutation(mutation)
        fun publish(message: Int) {
            if (mutation == null) transferNotice = message
            else if (mutation.owner === session) reportMutation(mutation,message)
        }
        if (!currentMutation()) return
        publish(R.string.file_applied)
        val ticket = unlockedTicket()
        clearListing()
        try {
            val refreshed = session.listRemoteDirectory(path)
            currentCoroutineContext().ensureActive()
            if (owns(session) && currentMutation()) {
                listingOwner = session
                listingTicket = ticket?.takeIf(VaultLease::current)
                directory = refreshed
            }
        }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { publish(R.string.file_refresh_failed) }
    }

    fun approvedUpload(
        review: FileDocumentReview<List<DocumentTransfer.Upload>>, owner: Session, names: List<String>, focused: () -> Boolean,
    ) {
        val requests = review.request
        if (requests.size != names.size) return
        val folder = requests.firstOrNull()?.folder ?: return
        if (requests.any { it.folder != folder } || !uploadNamesAllowed(folder,names,existing(folder))) return
        approveDocument(review,owner,focused,requests.mapIndexed { i, item -> item.copy(name = names[i]) })
    }

    fun approvedDownload(review: FileDocumentReview<DocumentTransfer.Download>, owner: Session, focused: () -> Boolean) =
        approveDocument(review,owner,focused,listOf(review.request))

    private fun approveDocument(
        review: FileDocumentReview<*>, owner: Session, focused: () -> Boolean, batch: List<DocumentTransfer>,
    ) {
        if (busy || !focused() || !showsDocumentReview(review,owner)) return
        clearDocumentReview(review)
        queue(batch,owner,review.ticket)
    }

    fun existing(folder: String): Set<String> =
        actions.verifiedSession?.let(::displayedDirectory)?.takeIf { it.path == folder }
            ?.entries?.mapTo(mutableSetOf()) { it.name }.orEmpty()

    fun copy(request: DocumentTransfer) {
        val owner = actions.verifiedSession ?: return
        queue(listOf(request),owner,VaultLease.owners.state.value.id)
    }

    private class TransferUnconfirmed : Exception()

    private fun queue(batch: List<DocumentTransfer>, owner: Session, ticket: Long) {
        fun sameApproval() = VaultLease.current(ticket) && ownsRoute(owner)
        val visibleUpload = (batch.singleOrNull() as? DocumentTransfer.Upload)?.expected?.let {
            VisibleUploadContinuation(::sameApproval, foreground, transferVisible)
        }
        fun current() = visibleUpload?.current() ?: (foreground() && sameApproval())
        fun requireCurrent() { if (!current()) throw TransferUnconfirmed() }
        val uploadOpened: (() -> Unit)? = if (visibleUpload == null) null else ({
            if (!visibleUpload.confirmedOpen()) throw TransferUnconfirmed()
        })
        var publication = RemotePublishReceipt()
        runRemote(batch, transferCurrent = { session -> session === owner && current() },
            publication = { publication.outcome }) { session ->
            runTransferBatch(batch,
                started = { index ->
                    if (!foreground()) throw TransferUnconfirmed()
                    requireCurrent()
                    publication = RemotePublishReceipt()
                    transfer = batch[index].row()
                    waiting = waiting.drop(1)
                },
                copy = { request -> send(session,request,publication,::requireCurrent,uploadOpened) },
                completed = { finish(ActivityResultCode.Success) })
            val last = batch.last()
            if (current() && last !is DocumentTransfer.Download) {
                if (owns(session)) refreshAfterChange(session,last.folder)
                else clearListing() // No new remote read while merely visible; browse afresh on return.
            }
        }
    }

    private suspend fun send(
        session: Session, request: DocumentTransfer, publication: RemotePublishReceipt, requireCurrent: () -> Unit,
        uploadOpened: (() -> Unit)?,
    ) {
        val start = SystemClock.elapsedRealtime()
        var last = 0L
        val total = request.copyDocument(resolver, session, publication,
            requireCurrent = { withContext(Dispatchers.Main.immediate) { requireCurrent() } },
            uploadOpened = uploadOpened?.let { opened -> { withContext(Dispatchers.Main.immediate) { opened() } } }) { done ->
            val now = SystemClock.elapsedRealtime()
            if (now - last >= 100 || done == request.expected) {
                last = now
                withContext(Dispatchers.Main.immediate) {
                    requireCurrent()
                    transfer = transfer?.copy(done = done,speed = bytesPerSecond(done,now - start))
                }
            }
        }
        currentCoroutineContext().ensureActive()
        requireCurrent()
        transfer = transfer?.copy(done = total)
    }

    private fun finish(status: ActivityResultCode) {
        transfer?.let { history = listOf(it.copy(status = status)) + history.take(MAX_BATCH_FILES - 1) }
        transfer = null
    }

    private fun runRemote(
        batch: List<DocumentTransfer> = emptyList(), log: Boolean = batch.isNotEmpty(),
        transferCurrent: ((Session) -> Boolean)? = null, publication: (() -> RemotePublishOutcome)? = null,
        mutation: MutationReceipt? = null,
        operation: suspend (Session) -> Unit,
    ) {
        // A reviewed file operation must not reconnect implicitly or migrate to a newer session.
        val session = actions.verifiedSession ?: return
        fun current() = (transferCurrent?.invoke(session) ?: owns(session)) &&
            (mutation == null || mutation.owner === session && VaultLease.current(mutation.ticket))
        // Only the active item has this receipt. Keep the existing owner-loss outcome, and
        // distinguish a lost final ACK even when the very same SSH session still looks live.
        fun transferOutcome(): ActivityResultCode? {
            if (transfer == null) return null
            return publication?.invoke().whenWaitStops { transferCurrent?.invoke(session) != false }
        }
        if (busy || !current()) return
        pending = scope.launch {
            if (!current()) return@launch
            busy = true
            error = 0
            clearNotices()
            var status = ActivityResultCode.Failed
            if (batch.isNotEmpty()) {
                tab = 2
                waiting = batch.map { it.row() }
            }
            if (log) ActivityLog.record(actions.workspace, ActivityKind.Transfer, ActivityResultCode.Started)
            try {
                operation(session)
                status = ActivityResultCode.Success
            } catch (e: CancellationException) {
                // Directory refresh can be cancelled after the actual write was acknowledged.
                status = when {
                    mutation?.acknowledged == true || transferNotice != 0 -> ActivityResultCode.Success
                    else -> transferOutcome() ?: ActivityResultCode.Cancelled
                }
                throw e
            } catch (_: TransferUnconfirmed) {
                status = transferOutcome() ?: ActivityResultCode.Warning
            } catch (e: Exception) {
                val outcome = transferOutcome()
                if (outcome != null) status = outcome
                else if (mutation != null && !mutation.acknowledged &&
                    (e is RemoteFileException.TimedOut || e is RemoteFileException.Unavailable || e is RemoteFileException.Failed)) {
                    // The same transport error can precede the request or follow its application.
                    status = ActivityResultCode.Warning
                    if (reportMutation(mutation,R.string.file_change_unconfirmed) && listingOwner === mutation.owner) {
                        clearListing()
                    }
                } else error = failure(e)
            } finally {
                finish(status)
                if (waiting.isNotEmpty()) {
                    val skipped = waiting.map { it.copy(skipped = true, status = ActivityResultCode.Cancelled) }
                    history = (skipped + history).take(MAX_BATCH_FILES)
                    waiting = emptyList()
                }
                if (log) ActivityLog.record(actions.workspace, ActivityKind.Transfer, status)
                busy = false
            }
        }
    }
}
