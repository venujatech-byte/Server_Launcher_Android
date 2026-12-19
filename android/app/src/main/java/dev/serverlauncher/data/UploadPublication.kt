package dev.serverlauncher.data

import java.io.InputStream
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.server_launcher_core.RemoteFileException

/** Shared finalization for an already-open upload on the exact reviewed transport. */
internal suspend fun publishOpenedUpload(
    receipt: RemotePublishReceipt,
    write: suspend () -> ULong,
    publish: suspend () -> Unit,
    discard: suspend () -> Unit,
    beforePublish: suspend () -> Unit = {},
): ULong {
    var publishing = false
    try {
        val total = write()
        currentCoroutineContext().ensureActive()
        beforePublish()
        currentCoroutineContext().ensureActive()
        receipt.acknowledge {
            publishing = true
            publish()
        }
        return total
    } finally {
        if (!publishing) withContext(NonCancellable) {
            withTimeoutOrNull(2500) {
                try { discard() }
                catch (_: RemoteFileException) { /* Original route gone: a private .part may remain. */ }
            }
        }
    }
}

/** A continued upload can only use the existing descriptor and private remote file handle. */
internal suspend fun pumpScopedUpload(
    input: InputStream,
    size: ULong,
    receipt: RemotePublishReceipt,
    requireCurrent: suspend () -> Unit,
    uploadOpened: (suspend () -> Unit)?,
    writeBlock: suspend (ByteArray) -> Unit,
    publish: suspend () -> Unit,
    discard: suspend () -> Unit,
    progress: suspend (ULong) -> Unit,
): ULong = publishOpenedUpload(receipt, write = {
    // Losing focus during the native open must not start reading or sending the file.
    // Enter the ordinary private staging cleanup before checking the handoff.
    uploadOpened?.invoke()
    val check = if (uploadOpened != null) requireCurrent else null
    sendBlocks(input, size,
        send = { block -> check?.invoke(); writeBlock(block) },
        beforeRead = check, progress = progress)
}, publish = publish, discard = discard, beforePublish = requireCurrent)
