package dev.serverlauncher.ui.screens

/** A scoped observation, never a saved profile, credential or proof of login. */
internal data class VncStartReceipt(val port: Int, val listenerVerified: Boolean) {
    val verifiedViewerPort: UShort?
        get() = port.takeIf { listenerVerified && it in 5901..5999 }?.toUShort()
}
