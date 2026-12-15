package dev.serverlauncher.data

// Only summarize familiar unit names. Do not infer a listener, certificate or readiness from them.
private val vncUnit = Regex("""(?:tiger)?vncserver(?:@:?[0-9]{1,5})?\.service""")

internal fun desktopUnit(name: String, protocol: ViewerProtocol): Boolean = when (name) {
    "gnome-remote-desktop.service" -> true
    "xrdp.service", "xrdp-sesman.service", "plasma-krdp_server.service", "krdpserver.service" ->
        protocol == ViewerProtocol.RDP
    "x11vnc.service", "wayvnc.service" -> protocol == ViewerProtocol.VNC
    else -> protocol == ViewerProtocol.VNC && vncUnit.matches(name)
}

/** Literal loopback and wildcard addresses in an Android viewer route to the phone, not the SSH host.
 * Parse only already validated numeric forms, never resolve a name or open a socket. */
internal fun phoneLocalAddress(address: String): Boolean {
    val host = address.removeSuffix(".").lowercase()
    if (host == "localhost" || host.endsWith(".localhost") || host == "0.0.0.0") return true
    if (!validRemoteAddress(address)) return false
    if (':' !in host) return host.startsWith("127.") && host.all { it == '.' || it.isDigit() }
    val halves = host.split("::")
    fun words(part: String) = part.split(':').filter(String::isNotEmpty).map { it.toInt(16) }
    val left = words(halves.first())
    val right = words(halves.getOrNull(1).orEmpty())
    val parts = left + List(8 - left.size - right.size) { 0 } + right
    return parts.take(5).all { it == 0 } && (parts[5] == 0 || parts[5] == 0xffff) &&
        ((parts[6] == 0 && parts[7] <= 1) || parts[6] ushr 8 == 127)
}
