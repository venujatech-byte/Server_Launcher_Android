package dev.serverlauncher.data

internal const val TAILSCALE_WAIT_MS = 180_000L

/** One verified SSH attempt. Never save a login token, URL or Android result in a Bundle. */
internal class TailscaleTicket(private val now: () -> Long) {
    private val started = now()
    private var token: String? = null
    private var externalStop = false
    private var closed = false

    var challenged = false
        private set
    val current get() = !closed && now() - started in 0L until TAILSCALE_WAIT_MS

    fun offer(value: String): Boolean {
        if (!current || challenged || value.length !in 10..64 ||
            value.any { it !in '0'..'9' && it !in 'a'..'f' }) return false
        token = value
        challenged = true
        return true
    }

    /** Construct the complete destination locally. No banner URI, query, port or fragment crosses. */
    fun takeLogin(): String? {
        val value = token ?: return null
        token = null
        if (!current) return null
        externalStop = true
        return "https://login.tailscale.com/a/" + value
    }

    fun permitStop(locked: Boolean): Boolean {
        val allowed = externalStop && !locked && current
        externalStop = false
        return allowed
    }

    fun resumed() { externalStop = false }

    fun clear() {
        token = null
        closed = true
        externalStop = false
    }
}
