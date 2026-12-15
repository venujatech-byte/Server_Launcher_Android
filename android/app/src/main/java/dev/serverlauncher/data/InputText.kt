package dev.serverlauncher.data

// codePointAt returns a surrogate only for unpaired UTF-16. Keep command validation
// and output rendering on the same code-point policy, including non-BMP format tags.
internal fun Int.isReviewable(multiline: Boolean = false): Boolean {
    if (this in 32..126) return true
    if (Character.isISOControl(this)) return multiline && (this == 9 || this == 10 || this == 13)
    return this !in 0xd800..0xdfff && this != 0x2028 && this != 0x2029 &&
        Character.getType(this) != Character.FORMAT.toInt()
}

/** UTF-8 size without allocating an encoded copy. Negative means unsafe for text review. */
internal fun String.reviewedUtf8Size(multiline: Boolean = false): Int {
    var bytes = 0
    var offset = 0
    while (offset < length) {
        val point = codePointAt(offset)
        offset += Character.charCount(point)
        if (!point.isReviewable(multiline)) return -1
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
