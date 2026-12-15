package dev.serverlauncher.data

/** Exact SSH fields, not a display name or server-supplied OS banner. */
internal data class PowerRoute(
    val workspace: String,
    val user: String,
    val address: String,
    val port: Int,
    val fingerprint: String,
    val restart: Boolean,
) {
    fun matches(preview: String, command: String): Boolean =
        workspace.isNotBlank() && port in 1..65535 && hasVerifiedRoute(true, address, fingerprint) &&
            user.isNotEmpty() && user.length <= 253 && user.none {
                it.isWhitespace() || it.isISOControl() || it.category == CharCategory.FORMAT || it in "[]"
            } && preview == "$user@[$address]:$port\n$fingerprint\n\n$command"
}

// Own the native task until the final tap. Only the admitting caller takes
// ownership; cancellation, expiry or disconnection close any unused handle.
internal class PowerReview<T : AutoCloseable>(
    val route: PowerRoute,
    val owner: Any,
    val preview: String,
    opened: Long,
    private var pending: T?,
) {
    private val gate = ReviewGate(opened)
    fun valid(current: PowerRoute?, session: Any?) = pending != null && route == current && owner === session

    fun admit(now: Long, current: PowerRoute?, session: Any?, foreground: Boolean): T? {
        if (!gate.admit(now, foreground && valid(current, session))) {
            retire()
            return null
        }
        return pending.also { pending = null }
    }

    fun retire() {
        gate.retire()
        val task = pending
        pending = null
        task?.close()
    }
}
