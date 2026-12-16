package dev.serverlauncher.data

import android.content.Context
import kotlinx.coroutines.CancellationException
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
    enum class Phase { Free, Open, Closing, Unavailable }
    data class Slot(val id: Long, val phase: Phase = Phase.Free)

    private val slot = MutableStateFlow(Slot(1L))
    val state = slot.asStateFlow()

    fun claim(seen: Slot): Long =
        if (seen.phase == Phase.Free && slot.compareAndSet(seen, Slot(seen.id, Phase.Open))) seen.id else 0L

    fun current(ticket: Long) = slot.value == Slot(ticket, Phase.Open)

    fun beginClose(ticket: Long) = slot.compareAndSet(Slot(ticket, Phase.Open), Slot(ticket, Phase.Closing))

    fun closed(ticket: Long, reusable: Boolean = true) = slot.compareAndSet(
        Slot(ticket, Phase.Closing), Slot(ticket + 1, if (reusable) Phase.Free else Phase.Unavailable)
    )

    /** Called while holding the vault operation lock. A failed close never gives another window a lease. */
    fun finishClose(ticket: Long, reusable: Boolean, release: () -> Unit) {
        if (slot.value != Slot(ticket, Phase.Closing)) return
        var confirmed = false
        try {
            release()
            confirmed = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: LinkageError) {
            // The component cannot affirm that its native state was retired.
        } catch (_: Exception) {
            // Keep blocking access if an ordinary native close also failed.
        } finally {
            closed(ticket, reusable && confirmed)
        }
    }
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
        var linkageFailed = false
        try {
            val data = block()
            if (current(ticket)) {
                owner = ticket
                data
            } else null
        } catch (e: LinkageError) {
            linkageFailed = true
            throw e
        } finally {
            // openNative may already have installed a key, even if Kotlin readback failed.
            if (owner != ticket || !current(ticket)) {
                try {
                    release()
                } catch (e: LinkageError) {
                    if (!linkageFailed) throw e
                } catch (e: Exception) {
                    // Do not mask the first linkage failure; the owner must stay unavailable.
                    if (!linkageFailed) throw e
                }
            }
        }
    }

    private fun release() {
        closeVault()
        owner = null
    }

    fun retire(ticket: Long, reusable: Boolean = true) {
        if (!owners.beginClose(ticket)) return
        io.launch {
            synchronized(lock) {
                // No new opener until the native key and pending recovery state are gone.
                owners.finishClose(ticket, reusable, ::release)
            }
        }
    }
}
