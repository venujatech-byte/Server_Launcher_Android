package dev.serverlauncher.data

/** A viewer is a different security boundary: never add a login, password, SSH pin or a file URI. */
internal enum class ViewerProtocol(val defaultPort: Int) { RDP(3389), VNC(5900) }

internal class ViewerRoute private constructor(
    val protocol: ViewerProtocol, val endpoint: String, val audio: Int, val lowBandwidth: Boolean,
) {
    val uri = when (protocol) {
        // Microsoft's Android client uses the legacy RDP attribute URI, not the Windows ms-rd: scheme.
        ViewerProtocol.RDP -> buildString {
            append("rdp://full%20address=s:$endpoint&authentication%20level=i:1&audiomode=i:$audio")
            if (lowBandwidth) append("&disable%20wallpaper=i:1&disable%20menu%20anims=i:1&disable%20full%20window%20drag=i:1")
        }
        ViewerProtocol.VNC -> "vnc://$endpoint"
    }

    companion object {
        fun from(protocol: ViewerProtocol, address: String, port: String, audio: Int = 2,
                 lowBandwidth: Boolean = false): ViewerRoute? {
            if (audio !in 0..2 || protocol == ViewerProtocol.VNC && (audio != 2 || lowBandwidth)) return null
            if (!validRemoteAddress(address) || port.length !in 1..5 || port.any { it !in '0'..'9' }) return null
            val number = port.toInt()
            if (number !in 1..65535) return null
            return ViewerRoute(protocol, endpointLabel(address, number), audio, lowBandwidth)
        }
    }
}

/** An Android private viewer can reach only the bounded VNC range on the verified SSH host. */
internal fun vncEditorPort(value: String): Int? {
    if (value.isEmpty() || value.any { it !in '0'..'9' }) return null
    val number = value.toIntOrNull() ?: return null
    return when {
        value.length <= 2 && number in 0..99 -> 5900 + number
        value.length == 4 && number in 5900..5999 -> number
        else -> null
    }
}
