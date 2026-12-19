package dev.serverlauncher.ui.screens

/** Holds no clipboard data. Never outlives 30 seconds from starting the approved offer. */
internal class ViewerPasteReceipt(private val offeredAt: Long) {
    fun remaining(now: Long): Long = if (offeredAt < 0L || now < offeredAt) 0L
        else (LIFETIME_MS - (now - offeredAt)).coerceAtLeast(0L)

    fun fresh(now: Long) = remaining(now) > 0L

    companion object { const val LIFETIME_MS = 30_000L }
}
