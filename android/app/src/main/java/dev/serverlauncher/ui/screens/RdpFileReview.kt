package dev.serverlauncher.ui.screens

import android.os.SystemClock
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import dev.serverlauncher.data.RdpDocument
import dev.serverlauncher.data.groupedFingerprint
import dev.serverlauncher.data.validRdpAccount
import dev.serverlauncher.ui.kit.BottomActions
import dev.serverlauncher.ui.kit.SectionHeader
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.RdpSecurity

/** Inline in the secure viewer dialog. Use a new immutable attempt per login, never the password itself. */
@Composable
internal fun RdpFileReview(
    document: RdpDocument, session: Any, attempt: Any, endpoint: String,
    principal: String, pin: ByteArray, mode: RdpSecurity, current: () -> Boolean,
    cancel: () -> Unit, connect: () -> Unit,
) {
    val login = remember(document) { attempt }
    val fingerprint = remember(document) { pin.copyOf() }
    val label = when (mode) {
        RdpSecurity.NLA -> "NLA"
        RdpSecurity.XRDP_TLS -> "xrdp with TLS"
    }
    val target = "SSH: $endpoint\nRDP: 127.0.0.1:3389 · $label\nUser: $principal\nTLS SHA-256:\n${groupedFingerprint(pin)}"
    val original = remember(document) { target }
    val close = { document.close(); cancel() }
    DisposableEffect(document) { onDispose { document.close() } }
    fun valid() = login === attempt && original == target && current() && validRdpAccount(principal) &&
        pin.size == 32 && pin.contentEquals(fingerprint) && pin.any { it != 0.toByte() } &&
        document.available(session, SystemClock.elapsedRealtime())
    val enabled = valid()
    val (share, dismiss) = reviewActions(document, enabled, close) {
        // Only the exact pending login in ViewerRun may consume this document.
        if (valid()) connect() else close()
    }
    SectionHeader("Share a file with this session?")
    Text("Shared.bin · ${document.size} bytes · read-only", style = Body, color = Ink)
    Text(target, style = Mono, color = Ink)
    Text("Windows: \\\\tsclient\\SHARED\\Shared.bin. The xrdp location depends on the server.", style = Body, color = Muted)
    Text("This verified RDP server may read or copy this snapshot before desktop login and until disconnect, depending on its policy; the phone file is unchanged and copies cannot be recalled.", style = Body, color = Orange)
    BottomActions("Share and connect", share, "Cancel", dismiss, enabled = enabled)
}
