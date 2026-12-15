package dev.serverlauncher.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val MAX_BATCH_FILES = 20

internal fun uploadNamesAllowed(folder: String, names: List<String>, existing: Set<String>): Boolean =
    names.size in 1..MAX_BATCH_FILES && names.toSet().size == names.size &&
        names.all { validDestination(folder,it) && it !in existing }

/** Unknown sizes and arithmetic overflow must not be presented as a smaller confirmed total. */
internal fun totalTransferSize(sizes: List<ULong?>): ULong? {
    var total = 0uL
    for (n in sizes) {
        if (n == null || n > ULong.MAX_VALUE - total) return null
        total += n
    }
    return total
}

internal fun bytesPerSecond(bytes: ULong, elapsedMillis: Long): ULong? =
    if (elapsedMillis < 1000 || bytes == 0uL) null
    else (bytes.toDouble() * 1000.0 / elapsedMillis.toDouble()).toULong()

/** A queue is an immutable snapshot, not a promise to retry. No item starts after failure or cancellation. */
internal suspend fun <T> runTransferBatch(
    selected: List<T>, started: (Int) -> Unit, copy: suspend (T) -> Unit, completed: () -> Unit,
) {
    require(selected.size in 1..MAX_BATCH_FILES)
    selected.toList().forEachIndexed { index, item ->
        currentCoroutineContext().ensureActive()
        started(index)
        copy(item)
        completed()
    }
}
