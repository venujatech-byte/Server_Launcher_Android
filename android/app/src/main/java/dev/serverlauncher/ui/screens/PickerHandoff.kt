package dev.serverlauncher.ui.screens

import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.*

private val authorityPattern = Regex("(?:[0-9]+@)?[A-Za-z0-9._-]{1,255}")
internal fun validGrantUri(uri: Uri) = uri.scheme == "content" && uri.toString().length <= 8192 &&
    uri.authority?.matches(authorityPattern) == true

/**
 * In-memory return capability, never a SavedStateHandle. Callers save only a random ticket ID.
 * Receiving a result grants no authority to transfer: consume it after unlock and review it first.
 */
internal abstract class PickerHandoff<S,K,P> : ViewModel() {
    class Ticket<S,K,P>(val workspace: S, val kind: K, val source: P, val limit: Int) {
        val id = UUID.randomUUID().toString()
        val started = SystemClock.elapsedRealtime()
        var result by mutableStateOf<List<Uri>?>(null)
            internal set
        fun valid() = SystemClock.elapsedRealtime() - started in 0L until LIFETIME
    }

    private var expiry: Job? = null
    var current by mutableStateOf<Ticket<S,K,P>?>(null)
        private set

    protected fun issue(workspace: S, kind: K, source: P, maxUris: Int): String {
        require(maxUris in 1..20)
        current?.let { clear(it.id) }
        val id = Ticket(workspace,kind,source,maxUris).also { current = it }.id
        expiry = viewModelScope.launch { delay(LIFETIME); clear(id) }
        return id
    }

    fun clear(id: String) {
        if (current?.id != id) return
        current = null
        expiry?.cancel()
        expiry = null
        onReleased()
    }

    open fun receive(id: String?, kind: K, uris: List<Uri>) {
        val ticket = current ?: return
        if (ticket.id != id || ticket.kind != kind || ticket.result != null) return
        // Older Android pickers need not enforce count caps, and callbacks can arrive after a lock.
        if (!ticket.valid() || uris.size > ticket.limit || !uris.all(::validGrantUri)) {
            clear(ticket.id)
            return
        }
        ticket.result = uris.distinct()
    }

    fun consume(id: String, workspace: S): Ticket<S,K,P>? {
        val ticket = current?.takeIf { it.id == id } ?: return null
        clear(id)
        return ticket.takeIf { it.workspace == workspace && it.result != null && it.valid() }
    }

    protected open fun onReleased() = Unit
    override fun onCleared() { current?.let { clear(it.id) } }
    private companion object { const val LIFETIME = 300_000L }
}
