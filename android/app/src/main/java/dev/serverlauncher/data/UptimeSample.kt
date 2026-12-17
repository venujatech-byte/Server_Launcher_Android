package dev.serverlauncher.data

/** An accepted host uptime sample anchored to Android's monotonic clock. */
internal class UptimeSample private constructor(
    private val seconds: Long,
    private val acceptedElapsedMs: Long,
) {
    internal data class Reading(val seconds: Long, val nextUpdateInMs: Long?)

    fun reading(nowElapsedMs: Long): Reading {
        if (nowElapsedMs < acceptedElapsedMs) return Reading(seconds, null)
        val ageMs = nowElapsedMs - acceptedElapsedMs
        val wholeSeconds = seconds + minOf(ageMs / 1_000L, Long.MAX_VALUE - seconds)
        if (wholeSeconds == Long.MAX_VALUE) return Reading(wholeSeconds, null)
        // The day/hour label omits minutes. Otherwise wake on the next host minute.
        val period = if (wholeSeconds >= 86_400L) 3_600L else 60L
        val wait = (period - wholeSeconds % period) * 1_000L - ageMs % 1_000L
        return Reading(wholeSeconds, wait)
    }

    companion object {
        fun accepted(seconds: ULong?, elapsedMs: Long): UptimeSample? =
            seconds?.toLong()?.takeIf { it >= 0L && elapsedMs >= 0L }?.let { UptimeSample(it, elapsedMs) }
    }
}
