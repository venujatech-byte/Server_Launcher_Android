package dev.serverlauncher.data

/** Never save callbacks or auth results in a Bundle. One purpose per challenge. */
internal class Challenge(private val now: () -> Long) {
    private var action: (() -> Unit)? = null
    private var requested = 0L
    val pending: Boolean get() = action != null
    val current: Boolean get() = pending && now() - requested in 0L..90_000L

    fun begin(operation: () -> Unit): Boolean {
        if (pending) return false
        action = operation
        requested = now()
        return true
    }

    fun finish(approved: Boolean): Boolean {
        val next = action?.takeIf { approved && current }
        action = null
        next?.invoke()
        return next != null
    }
}

internal fun idleExpired(now: Long, interaction: Long, minutes: Int): Boolean =
    minutes > 0 && now - interaction >= minutes * 60_000L
