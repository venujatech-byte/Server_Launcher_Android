package dev.serverlauncher.data

/** A viewer is a different security boundary: never add a login, password, SSH pin or a file URI. */
internal enum class ViewerProtocol(val defaultPort: Int) { RDP(3389), VNC(5900) }

internal class ViewerRoute private constructor(val protocol: ViewerProtocol, val endpoint: String) {
    val uri = when (protocol) {
        // Microsoft's Android client uses the legacy RDP attribute URI, not the Windows ms-rd: scheme.
        ViewerProtocol.RDP -> "rdp://full%20address=s:$endpoint"
        ViewerProtocol.VNC -> "vnc://$endpoint"
    }

    companion object {
        fun from(protocol: ViewerProtocol, address: String, port: String): ViewerRoute? {
            if (!validRemoteAddress(address) || port.length !in 1..5 || port.any { it !in '0'..'9' }) return null
            val number = port.toInt()
            if (number !in 1..65535) return null
            return ViewerRoute(protocol, endpointLabel(address, number))
        }
    }
}
