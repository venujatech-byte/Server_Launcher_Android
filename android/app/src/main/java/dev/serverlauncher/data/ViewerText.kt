package dev.serverlauncher.data

internal fun validViewerText(value: CharSequence) = validLine(value,128,false)
internal fun validClipboardText(value: String, latin1: Boolean) = validLine(value,4096,latin1)

/** Single line only. Reject malformed UTF-16 before UTF-8 encoding can substitute another character. */
private fun validLine(value: CharSequence, limit: Int, latin1: Boolean): Boolean {
    if (value.length !in 1..(limit * 2)) return false
    var count = 0
    var at = 0
    while (at < value.length) {
        val scalar = Character.codePointAt(value,at)
        if (++count > limit || latin1 && scalar > 255 ||
            scalar in 0xd800..0xdfff || Character.isISOControl(scalar) ||
            scalar == 0x061c || scalar in 0x200b..0x200f || scalar in 0x2028..0x202e ||
            scalar in 0x2066..0x2069 || scalar == 0xfeff) return false
        at += Character.charCount(scalar)
    }
    return true
}
