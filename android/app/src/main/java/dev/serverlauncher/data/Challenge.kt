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

    private var stopped = false
    var awaitingResume = false
        private set
    val expiredAfterStop: Boolean get() = stopped && !current

    /** Keyguard can stop our Activity. A result from before a new stop is no longer usable. */
    fun holdForPrompt(): Boolean {
        if (awaitingResume) finish(false)
        stopped = current
        return stopped
    }

    /** Activity results precede onResume. Keep the one-shot action dormant until then. */
    fun result(approved: Boolean, resumed: Boolean, relock: () -> Unit): Boolean? {
        if (!pending) return null
        awaitingResume = approved && current && !resumed
        if (awaitingResume) return null
        val crossedStop = stopped
        val granted = finish(approved && resumed)
        if (crossedStop && !granted) relock()
        return granted
    }

    fun finish(approved: Boolean): Boolean {
        stopped = false
        awaitingResume = false
        val next = action?.takeIf { approved && current }
        action = null
        next?.invoke()
        return next != null
    }
}

internal fun idleExpired(now: Long, interaction: Long, minutes: Int): Boolean =
    minutes > 0 && now - interaction >= minutes * 60_000L
