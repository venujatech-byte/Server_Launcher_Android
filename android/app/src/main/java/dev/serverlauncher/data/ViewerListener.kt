package dev.serverlauncher.data

import uniffi.server_launcher_core.SocketRow

internal enum class ViewerListener { None, Loopback, Wildcard, Other }

internal fun viewerListener(rows: List<SocketRow>, port: UShort): ViewerListener {
    var result = ViewerListener.None
    for (row in rows) {
        if (row.udp || row.port != port) continue
        when (row.address) {
            "0.0.0.0", "*", "::", "[::]", "0:0:0:0:0:0:0:0", "[0:0:0:0:0:0:0:0]" ->
                return ViewerListener.Wildcard
            "127.0.0.1" -> if (result == ViewerListener.None) result = ViewerListener.Loopback
            else -> result = ViewerListener.Other
        }
    }
    return result
}
