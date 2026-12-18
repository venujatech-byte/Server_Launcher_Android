package dev.serverlauncher.data

internal enum class RdpSize(val width: UShort, val height: UShort) {
    Small(800u,600u), Standard(1024u,768u), Wide(1280u,720u)
}

/** A requested fixed size; matches the bounds of native RDP Login::new. */
@ConsistentCopyVisibility
internal data class RdpCustomSize private constructor(val width: UShort, val height: UShort) {
    companion object {
        fun parse(width: String, height: String): RdpCustomSize? {
            fun pixels(value: String) = value.takeIf { it.length in 1..4 && it.all { c -> c in '0'..'9' } }?.toInt()
            val w = pixels(width) ?: return null
            val h = pixels(height) ?: return null
            if (w !in 640..1920 || w % 4 != 0 || h !in 480..1200) return null
            return RdpCustomSize(w.toUShort(),h.toUShort())
        }
    }
}

private const val name = "[A-Za-z0-9._-](?:[A-Za-z0-9._ -]{0,126}[A-Za-z0-9._-])?"
private const val domain = "[A-Za-z0-9](?:[A-Za-z0-9.-]{0,62}[A-Za-z0-9])?"
private val principal = Regex("(?:(?:$domain\\\\)?$name|$name@$domain)")
internal fun validRdpAccount(value: CharSequence) = value.length in 1..193 && principal.matches(value)

private val digest = Regex("[0-9a-fA-F]{64}|[0-9a-fA-F]{2}(?::[0-9a-fA-F]{2}){31}")

/** SHA-256 over the complete DER certificate, not an SSH key pin or a SHA-1 thumbprint. */
internal fun rdpFingerprint(value: String): ByteArray? {
    if (!digest.matches(value)) return null
    val stride = if (value.length == 64) 2 else 3
    return ByteArray(32) {
        val i = stride * it
        (value[i].digitToInt(16) * 16 + value[i+1].digitToInt(16)).toByte()
    }.takeUnless { bytes -> bytes.all { it == 0.toByte() } }
}

internal fun groupedFingerprint(bytes: ByteArray): String = buildString {
    val hex = "0123456789ABCDEF"
    for ((i,byte) in bytes.withIndex()) {
        if (i > 0) append(if (i % 8 == 0) '\n' else ':')
        val n = byte.toInt() and 255
        append(hex[n shr 4]).append(hex[n and 15])
    }
}

internal fun rdpPasswordBytes(value: CharSequence): ByteArray? = passwordBytes(value, 512) {
    it == '\u0000' || it == '\n' || it == '\r'
}
