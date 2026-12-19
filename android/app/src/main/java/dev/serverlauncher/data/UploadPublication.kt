package dev.serverlauncher.data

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
