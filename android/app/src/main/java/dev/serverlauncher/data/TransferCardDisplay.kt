package dev.serverlauncher.data

internal enum class TransferCardPhase { Moving, Confirming, FinalizingArchive, Stopping }

internal data class TransferCardDisplay(val phase: TransferCardPhase, val fraction: Float?)

/** There is deliberately no Finished phase for an active item, even after the final source byte. */
internal fun measuredTransferCard(
    done: ULong, expected: ULong?, isArchive: Boolean, stopRequested: Boolean,
): TransferCardDisplay {
    val allBytesMoved = expected?.let { it > 0uL && done == it } == true
    val phase = when {
        stopRequested -> TransferCardPhase.Stopping
        allBytesMoved && isArchive -> TransferCardPhase.FinalizingArchive
        allBytesMoved -> TransferCardPhase.Confirming
        else -> TransferCardPhase.Moving
    }
    val fraction = if (phase == TransferCardPhase.Moving) expected?.takeIf { it > 0uL && done < it }?.let {
        (done.toDouble() / it.toDouble()).toFloat().coerceIn(0f,.999f)
    } else null
    return TransferCardDisplay(phase,fraction)
}
