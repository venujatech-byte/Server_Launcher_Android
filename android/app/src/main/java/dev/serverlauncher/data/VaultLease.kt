package dev.serverlauncher.data

import android.content.Context
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.Workspaces
import uniffi.server_launcher_core.closeVault

/** Serialize key installation and retirement off the main thread, including on rotation. */
internal object VaultLease {
    private val epoch = AtomicLong()
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var owner: Long? = null

    fun claim(): Long {
        val next = epoch.incrementAndGet()
        io.launch {
            synchronized(lock) {
                if (current(next) && owner != null && owner != next) release()
            }
        }
        return next
    }

    fun current(ticket: Long) = epoch.get() == ticket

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
        val retired = epoch.compareAndSet(ticket, ticket + 1)
        io.launch {
            synchronized(lock) {
                // Even with no owner the lock screen may hold a pending recovery proposal.
                if (owner == ticket || retired && owner == null && current(ticket + 1)) release()
            }
        }
    }
}
