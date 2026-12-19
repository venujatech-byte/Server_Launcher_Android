package dev.serverlauncher.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.*
import uniffi.server_launcher_core.RemoteEntry
import uniffi.server_launcher_core.RemoteTransfer
import uniffi.server_launcher_core.Session

/** A temporary, single-document SAF grant. Never persist the URI or forward it to SSH or Termux. */
internal data class AndroidDocument(val uri: Uri, val displayName: String, val size: ULong?)

private fun checkGrant(uri: Uri) {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) throw IOException()
}

internal suspend fun ContentResolver.describeDocument(uri: Uri): AndroidDocument = withContext(Dispatchers.IO) {
    checkGrant(uri)
    val projection = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    query(uri, projection, null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) throw IOException()
        val name = cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
        val column = cursor.getColumnIndex(OpenableColumns.SIZE)
        val size = if (column < 0 || cursor.isNull(column)) null else cursor.getLong(column).takeIf { it >= 0 }?.toULong()
        if (name == null || !validFileName(name)) throw IOException()
        AndroidDocument(uri, name, size)
    } ?: throw IOException()
}

internal sealed interface DocumentTransfer {
    val folder: String
    val name: String
    val expected: ULong?

    data class Upload(override val folder: String, override val name: String, val document: AndroidDocument) : DocumentTransfer {
        override val expected = document.size
    }
    data class Download(override val folder: String, val file: RemoteEntry, val destination: AndroidDocument) : DocumentTransfer {
        override val name = file.name
        override val expected = file.size
    }
    data class Compress(val file: RemoteEntry, override val folder: String, override val name: String) : DocumentTransfer {
        override val expected = file.size
    }
    data class Copy(val source: String, val file: RemoteEntry, override val folder: String, override val name: String) : DocumentTransfer {
        override val expected = file.size
    }
}

private suspend fun DocumentTransfer.publish(
    session: Session, receipt: RemotePublishReceipt, expectedSize: ULong? = expected,
    write: suspend (RemoteTransfer) -> ULong,
): ULong {
    currentCoroutineContext().ensureActive()
    return session.beginRemoteUpload(folder, name, expectedSize).use { transfer ->
        publishOpenedUpload(receipt, write = { write(transfer) },
            publish = { transfer.endUpload(true) }, discard = { transfer.endUpload(false) })
    }
}

private suspend fun DocumentTransfer.Upload.publishScoped(
    session: Session, receipt: RemotePublishReceipt, size: ULong, stream: InputStream,
    requireCurrent: suspend () -> Unit, uploadOpened: (suspend () -> Unit)?, progress: suspend (ULong) -> Unit,
): ULong {
    requireCurrent()
    return session.prepareScopedUpload(folder, name, size).use { upload ->
        try {
            requireCurrent()
            currentCoroutineContext().ensureActive()
            upload.start()
            pumpScopedUpload(stream, size, receipt, requireCurrent, uploadOpened,
                upload::writeBlock, upload::publish, upload::discard, progress)
        } finally {
            // Local revocation is one-shot and does not close the original SSH session.
            upload.revoke()
        }
    }
}

internal suspend fun DocumentTransfer.copyDocument(
    resolver: ContentResolver, session: Session, receipt: RemotePublishReceipt,
    requireCurrent: suspend () -> Unit, uploadOpened: (suspend () -> Unit)? = null, progress: suspend (ULong) -> Unit,
): ULong = withContext(Dispatchers.IO) {
    when (val request = this@copyDocument) {
        is DocumentTransfer.Upload -> {
            // Refuse a visibly changed source between confirmation and opening it.
            if (uploadOpened != null) requireCurrent()
            if (resolver.describeDocument(request.document.uri) != request.document) throw IOException()
            if (uploadOpened != null) requireCurrent()
            val source = resolver.openInputStream(request.document.uri) ?: throw IOException()
            source.use { stream ->
                val size = request.expected
                if (size != null) {
                    request.publishScoped(session, receipt, size, stream, requireCurrent, uploadOpened, progress)
                } else {
                    // Provider did not supply a size at review. Keep the existing
                    // reviewed streaming path; never fall back after a scoped failure.
                    request.publish(session, receipt) { transfer ->
                        sendBlocks(stream, null, transfer::writeBlock, progress = progress)
                    }
                }
            }
        }
        is DocumentTransfer.Copy -> {
            session.beginRemoteDownload(request.source, request.file).use { source ->
                request.publish(session,receipt) { target ->
                    relayBlocks(request.expected, { source.readBlock() }, target::writeBlock, progress)
                }
            }
        }
        is DocumentTransfer.Compress -> {
            val size = expected ?: throw IOException()
            val archive = session.beginRemoteDownload(folder,file).use { source ->
                reviewedZip(file.name,size,{ source.readBlock() },progress)
            }
            try {
                request.publish(session,receipt,archive.size.toULong()) { target ->
                    var offset = 0
                    while (offset < archive.size) {
                        currentCoroutineContext().ensureActive()
                        val end = minOf(offset + FILE_BLOCK_SIZE,archive.size)
                        val block = archive.copyOfRange(offset,end)
                        try { target.writeBlock(block) } finally { block.fill(0) }
                        offset = end
                    }
                    size
                }
            } finally { archive.fill(0) }
        }
        is DocumentTransfer.Download -> {
            val target = request.destination
            if (target.size != null && target.size != 0uL) throw IOException()
            session.beginRemoteDownload(request.folder, request.file).use { transfer ->
                currentCoroutineContext().ensureActive()
                if (resolver.describeDocument(target.uri) != target) throw IOException()
                currentCoroutineContext().ensureActive()
                val output = resolver.openOutputStream(target.uri, "wt") ?: throw IOException()
                output.use { stream -> receiveBlocks(stream, request.expected, transfer::readBlock, progress) }
            }
        }
    }
}
