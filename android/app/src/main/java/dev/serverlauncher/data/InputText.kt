package dev.serverlauncher.data

/** UTF-8 size without allocating an encoded copy. Negative means unsafe for text review. */
internal fun String.reviewedUtf8Size(multiline: Boolean = false): Int {
    var bytes = 0
    var offset = 0
    while (offset < length) {
        val point = codePointAt(offset)
        offset += Character.charCount(point)
        if (point !in 32..126) {
            if (Character.isISOControl(point) &&
                !(multiline && (point == 9 || point == 10 || point == 13))) return -1
            // codePointAt returns a surrogate only for an unpaired UTF-16 code unit.
            if (point in 0xd800..0xdfff || point == 0x2028 || point == 0x2029 ||
                Character.getType(point) == Character.FORMAT.toInt()) return -1
        }
        bytes += when {
            point <= 0x7f -> 1
            point <= 0x7ff -> 2
            point <= 0xffff -> 3
            else -> 4
        }
        if (bytes < 0) return -1
    }
    return bytes
}
