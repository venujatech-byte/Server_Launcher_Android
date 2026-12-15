package dev.serverlauncher.ui.screens

import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.*

internal const val GALLERY_LIMIT = 9
internal enum class DevicePick { DOCUMENT, PHOTO, COPY }

/** The opaque id, never a URI, bitmap, file name or bytes, goes into Android's saved state.
 * The activity retains just one short-lived approval while the credential gate replaces Shell. */
internal class DeviceHandoff : ViewModel() {
    class Ticket(val workspace: String, val kind: DevicePick, val source: Uri?) {
        val id = UUID.randomUUID().toString()
        val started = SystemClock.elapsedRealtime()
        var result by mutableStateOf<List<Uri>?>(null)
    }

    private var expiry: Job? = null
    var current by mutableStateOf<Ticket?>(null)
        private set

    fun begin(workspace: String, kind: DevicePick, source: Uri?): String {
        require((kind == DevicePick.COPY) == (source != null))
        require(source == null || source.scheme == "content" && source.toString().length <= 8192)
        expiry?.cancel()
        val id = Ticket(workspace, kind, source).also { current = it }.id
        expiry = viewModelScope.launch { delay(LIFETIME); clear(id) }
        return id
    }

    fun clear(id: String) {
        if (current?.id != id) return
        current = null
        expiry?.cancel()
        expiry = null
    }

    fun receive(id: String?, kind: DevicePick, uris: List<Uri>) {
        val ticket = current ?: return
        if (ticket.id != id || ticket.kind != kind || ticket.result != null) return
        // Older Android document pickers need not honor the requested maximum.
        val limit = if (kind == DevicePick.PHOTO) GALLERY_LIMIT else 1
        if (uris.size > limit || uris.any { it.scheme != "content" || it.toString().length > 8192 }) {
            clear(ticket.id)
            return
        }
        ticket.result = uris.distinct()
    }

    fun consume(id: String, workspace: String): Ticket? {
        val ticket = current?.takeIf { it.id == id } ?: return null
        clear(id)
        return ticket.takeIf { it.workspace == workspace && it.result != null &&
            SystemClock.elapsedRealtime() - it.started in 0L until LIFETIME }
    }

    override fun onCleared() { current = null }
    private companion object { const val LIFETIME = 300_000L }
}
