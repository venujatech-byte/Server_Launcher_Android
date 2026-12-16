package dev.serverlauncher.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.Workspaces
import uniffi.server_launcher_core.closeVault

/** One window at a time. A prompt can claim only the exact free generation it saw. */
internal class VaultOwners {
    enum class Phase { Free, Open, Closing }
    data class Slot(val id: Long, val phase: Phase = Phase.Free)

    private val slot = MutableStateFlow(Slot(1L))
    val state = slot.asStateFlow()

    fun claim(seen: Slot): Long =
        if (seen.phase == Phase.Free && slot.compareAndSet(seen, Slot(seen.id, Phase.Open))) seen.id else 0L

    fun current(ticket: Long) = slot.value == Slot(ticket, Phase.Open)

    fun beginClose(ticket: Long) = slot.compareAndSet(Slot(ticket, Phase.Open), Slot(ticket, Phase.Closing))

    fun closed(ticket: Long) = slot.compareAndSet(Slot(ticket, Phase.Closing), Slot(ticket + 1))
}

/** Serialize key installation and retirement off the main thread, including on rotation. */
internal object VaultLease {
    val owners = VaultOwners()
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var owner: Long? = null

    fun current(ticket: Long) = owners.current(ticket)

    fun open(context: Context, ticket: Long): Workspaces? = install(ticket) { Storage.open(context) }

    fun install(ticket: Long, block: () -> Workspaces): Workspaces? = synchronized(lock) {
        if (!current(ticket)) return@synchronized null
        if (owner != null) release()
        try {
            val data = block()
            if (current(ticket)) {
                owner = ticket
                data
            } else null
        } finally {
            // openNative may already have installed a key, even if Kotlin readback failed.
            if (owner != ticket || !current(ticket)) release()
        }
    }

    private fun release() {
        closeVault()
        owner = null
    }

    fun retire(ticket: Long) {
        if (!owners.beginClose(ticket)) return
        io.launch {
            synchronized(lock) {
                // No new opener until the native key and pending recovery state are gone.
                release()
                owners.closed(ticket)
            }
        }
    }
}
