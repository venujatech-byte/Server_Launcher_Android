package dev.serverlauncher.data

import java.nio.ByteBuffer
import java.nio.CharBuffer

internal const val SSH_PASSWORD_LIMIT = 4096

internal fun sshPasswordBytes(value: CharSequence): ByteArray? =
    passwordBytes(value, SSH_PASSWORD_LIMIT, Char::isISOControl)

/** Reject malformed UTF-16 and oversized UTF-8. Preserve spaces and avoid an immutable String. */
internal inline fun passwordBytes(value: CharSequence, limit: Int, forbidden: (Char) -> Boolean): ByteArray? {
    if (value.length !in 1..limit || value.any(forbidden)) return null
    val buf = ByteBuffer.allocate(limit)
    return try {
        val encoder = Charsets.UTF_8.newEncoder()
        if (encoder.encode(CharBuffer.wrap(value), buf, true).isUnderflow && encoder.flush(buf).isUnderflow)
            buf.array().copyOf(buf.position())
        else null
    } finally { buf.array().fill(0) }
}
