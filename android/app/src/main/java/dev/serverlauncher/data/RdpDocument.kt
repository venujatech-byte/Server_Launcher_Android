package dev.serverlauncher.data

import java.io.InputStream

internal const val RDP_FILE_LIMIT = 1024 * 1024
internal const val RDP_FILE_LIFETIME = 120_000L

/** A one-use snapshot, never a directory, path, URI, provider name or open stream. */
internal class RdpDocument(private var owner: Any?, private val issued: Long) : AutoCloseable {
    private var storage: ByteArray? = ByteArray(8192)
    private var complete = false
    var size = 0
        private set

    /** The provider may lie about size, return zero, or unblock after revocation. */
    internal fun read(input: InputStream) {
        val part = ByteArray(8192)
        try {
            while (true) {
                // At the limit, ask for exactly one extra byte, never accept a prefix.
                val room = minOf(part.size, RDP_FILE_LIMIT + 1 - size)
                val n = input.read(part, 0, room)
                if (n == -1) break
                check(n in 1..room && size + n <= RDP_FILE_LIMIT)
                synchronized(this) {
                    val bytes = checkNotNull(storage)
                    check(!complete)
                    if (size + n > bytes.size) {
                        storage = bytes.copyOf(bytes.size * 2)
                        bytes.fill(0)
                    }
                    part.copyInto(checkNotNull(storage), size, 0, n)
                    size += n
                }
                part.fill(0, 0, n)
            }
            synchronized(this) {
                check(!complete && storage != null && size > 0)
                complete = true
            }
        } catch (t: Throwable) {
            close()
            throw t
        } finally { part.fill(0) }
    }

    @Synchronized fun available(session: Any?, now: Long) =
        complete && storage != null && session != null && owner === session && now - issued in 0L until RDP_FILE_LIFETIME

    fun remaining(now: Long) = (RDP_FILE_LIFETIME - (now - issued)).coerceIn(0L, RDP_FILE_LIFETIME)

    /** Called only from final consent; the login owner must wipe the transferred array. */
    @Synchronized fun take(session: Any?, now: Long): ByteArray? {
        if (!available(session, now)) { close(); return null }
        val bytes = checkNotNull(storage)
        storage = null
        owner = null
        if (bytes.size == size) return bytes
        return try { bytes.copyOf(size) } finally { bytes.fill(0) }
    }

    @Synchronized override fun close() {
        owner = null
        storage?.fill(0)
        storage = null
    }
}
