package dev.serverlauncher.data

private val dnsLabel = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
private val numericLabel = Regex("(?i)(?:[0-9]+|0x[0-9a-f]+)")
private val hextet = Regex("[0-9a-fA-F]{1,4}")
private val sshPin = Regex("SHA256:[A-Za-z0-9+/]{43}")

/** Validate a single host, never a URI, command, username or host:port pair. No DNS lookups. */
internal fun validRemoteAddress(address: String): Boolean {
    if (address.length !in 1..253) return false
    if (':' in address) {
        val halves = address.split("::")
        if (halves.size > 2) return false
        val parts = halves.filter(String::isNotEmpty).flatMap { it.split(':') }
        return parts.all(hextet::matches) &&
            if (halves.size == 2) parts.size < 8 else parts.size == 8
    }
    val labels = address.removeSuffix(".").split('.')
    if (labels.all(numericLabel::matches)) {
        // Avoid URL clients and SSH interpreting abbreviated, hexadecimal or octal addresses differently.
        return !address.endsWith('.') && labels.size == 4 && labels.all {
            it.length in 1..3 && (it.length == 1 || it.first() != '0') && it.toIntOrNull() in 0..255
        }
    }
    return labels.all(dnsLabel::matches)
}

internal fun hasVerifiedRoute(strict: Boolean, address: String, pin: String?) =
    strict && validRemoteAddress(address) && pin != null && sshPin.matches(pin)

internal fun mayConnectAutomatically(optedIn: Boolean, identityReady: Boolean, pinned: Boolean, locked: Boolean) =
    optedIn && identityReady && pinned && !locked

internal fun endpointLabel(address: String, port: Int) =
    if (':' in address) "[$address]:$port" else "$address:$port"

/** A nickname is not a trust boundary. Display the actual endpoint and account separately. */
internal fun accountEndpoint(address: String, port: Int, user: String) = buildString {
    append(endpointLabel(address,port)).append(" · ")
    for (c in user) {
        if (c.category == CharCategory.FORMAT || c.isISOControl()) append("U+").append(c.code.toString(16))
        else append(c)
    }
}
