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
        // This ID is opaque. Accept only ASCII characters safe in one fixed HTTPS path segment.
        if (!current || challenged || value.length !in 1..128 ||
            value.any { it !in '0'..'9' && it !in 'a'..'z' && it !in 'A'..'Z' && it != '-' && it != '_' }
        ) return false
        token = value
        challenged = true
        return true
    }

    /** Construct the fixed destination locally. Only a successful launch consumes the ticket. */
    fun openLogin(open: (String) -> Unit): Boolean {
        val value = token ?: return false
        token = null
        if (!current) return false
        try { open("https://login.tailscale.com/a/" + value) }
        catch (e: RuntimeException) {
            if (current) token = value
            throw e
        }
        externalStop = current
        return true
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
