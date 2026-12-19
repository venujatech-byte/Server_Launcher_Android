package dev.serverlauncher.data

import java.util.concurrent.atomic.AtomicReference
import uniffi.server_launcher_core.RemoteFileException

internal enum class RemotePublishOutcome { NotAttempted, Unconfirmed, Acknowledged, Rejected }

/** One item, one publish. The IO pump records the final ACK before returning to its waiting UI. */
internal class RemotePublishReceipt {
    private val state = AtomicReference(RemotePublishOutcome.NotAttempted)
    val outcome: RemotePublishOutcome get() = state.get()

    suspend fun acknowledge(request: suspend () -> Unit) {
        check(state.compareAndSet(RemotePublishOutcome.NotAttempted, RemotePublishOutcome.Unconfirmed))
        try {
            request()
            state.set(RemotePublishOutcome.Acknowledged)
        } catch (e: RemoteFileException) {
            if (e !is RemoteFileException.TimedOut && e !is RemoteFileException.Unavailable &&
                e !is RemoteFileException.Failed) state.set(RemotePublishOutcome.Rejected)
            throw e
        }
    }
}

/** Owner loss can make a missing ACK uncertain, but cannot undo a recorded ACK for this item. */
internal fun RemotePublishOutcome?.whenWaitStops(ownerCurrent: () -> Boolean): ActivityResultCode? = when {
    this == RemotePublishOutcome.Acknowledged -> ActivityResultCode.Success
    this == RemotePublishOutcome.Unconfirmed || !ownerCurrent() -> ActivityResultCode.Warning
    else -> null
}
