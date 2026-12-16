package dev.serverlauncher.data

import java.util.zip.CRC32

internal const val MAX_RDP_PNG_ENCODED = 2 * 1024 * 1024
private const val MAX_EDGE = 1024
private const val MAX_PIXELS = 320_000L
private const val MAX_WIRE_BYTES = 1024 * 1024L
private const val DIB_AND_CLIP_HEADER = 40L + 8L
private const val MAX_CHUNKS = 2_048

internal data class RdpPngSize(val width: Int, val height: Int)

internal fun validRdpPngSize(width: Int, height: Int): Boolean {
    if (width !in 1..MAX_EDGE || height !in 1..MAX_EDGE) return false
    val stride = (width * 3L + 3L) / 4L * 4L
    return width.toLong() * height <= MAX_PIXELS && DIB_AND_CLIP_HEADER + stride * height <= MAX_WIRE_BYTES
}

private fun ByteArray.u32(at: Int): Long =
    ((this[at].toLong() and 255L) shl 24) or
        ((this[at + 1].toLong() and 255L) shl 16) or
        ((this[at + 2].toLong() and 255L) shl 8) or (this[at + 3].toLong() and 255L)

private val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
private fun tag(name: String) = name.fold(0) { value, ch -> (value shl 8) or ch.code }
private val IHDR = tag("IHDR")
private val IDAT = tag("IDAT")
private val IEND = tag("IEND")
private val PLTE = tag("PLTE")
private val TEXT = tag("tEXt")
private val TIME = tag("tIME")
private val TRNS = tag("tRNS")
// Only common bounded, uncompressed ancillary chunks. Compressed profiles/text,
// Exif, APNG chunks and unknown types never reach ImageDecoder.
private val EXACT_LENGTH = mapOf(tag("sRGB") to 1, tag("gAMA") to 4, tag("cHRM") to 32,
    tag("pHYs") to 9, TIME to 7)

/** Checks the entire container before passing bytes to the platform decoder. */
internal fun inspectRdpPng(encoded: ByteArray, mime: String?, checkpoint: () -> Unit = {}): RdpPngSize? {
    if (mime != null && (mime.any { it.code > 127 } || !mime.equals("image/png", ignoreCase = true))) return null
    if (encoded.size !in 57..MAX_RDP_PNG_ENCODED || PNG.indices.any { encoded[it] != PNG[it] }) return null
    if (encoded.u32(8) != 13L || encoded.u32(12).toInt() != IHDR) return null
    val width = encoded.u32(16)
    val height = encoded.u32(20)
    if (width > MAX_EDGE || height > MAX_EDGE || !validRdpPngSize(width.toInt(), height.toInt())) return null

    val depth = encoded[24].toInt()
    val kind = encoded[25].toInt()
    val validDepth = when (kind) {
        0 -> depth in listOf(1, 2, 4, 8, 16)
        3 -> depth in listOf(1, 2, 4, 8)
        2, 4, 6 -> depth == 8 || depth == 16
        else -> false
    }
    if (!validDepth || encoded[26].toInt() != 0 || encoded[27].toInt() != 0 || encoded[28].toInt() !in 0..1)
        return null
    val crc = CRC32()
    val unique = mutableSetOf<Int>()
    var palette = 0
    var cursor = PNG.size
    var data = false
    var payload = false
    var endedData = false
    repeat(MAX_CHUNKS) { index ->
        checkpoint()
        val remain = encoded.size - cursor
        if (remain < 12) return null
        val length = encoded.u32(cursor)
        if (length > remain - 12L) return null
        val count = length.toInt()
        val type = encoded.u32(cursor + 4).toInt()
        val end = cursor + count + 12
        crc.reset()
        crc.update(encoded, cursor + 4, count + 4)
        if (crc.value != encoded.u32(end - 4)) return null
        if (type != IDAT && type != TEXT && !unique.add(type)) return null
        when (type) {
            IHDR -> if (index != 0 || count != 13) return null
            IDAT -> {
                if (endedData || kind == 3 && palette == 0) return null
                data = true
                payload = payload || count > 0
            }
            IEND -> return if (count == 0 && payload && end == encoded.size) {
                RdpPngSize(width.toInt(), height.toInt())
            } else null
            PLTE -> {
                if (data || kind == 0 || kind == 4 || count !in 3..768 || count % 3 != 0) return null
                palette = count / 3
                if (kind == 3 && palette > (1 shl depth)) return null
            }
            TRNS -> if (data || when (kind) {
                0 -> count != 2
                2 -> count != 6
                3 -> count !in 1..palette
                else -> true
            }) return null
            TEXT -> if (count !in 1..4096) return null
            else -> if (EXACT_LENGTH[type] != count || data && type != TIME) return null
        }
        if (data && type != IDAT) endedData = true
        cursor = end
    }
    return null
}
