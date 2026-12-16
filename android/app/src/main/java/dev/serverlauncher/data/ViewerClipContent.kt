package dev.serverlauncher.data

import android.content.ClipData
import android.content.ClipDescription
import android.os.Build
import java.nio.charset.CharacterCodingException

private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"

/** Inspect the single explicit clip. Never coerce a URI, load a stream or fetch rich content. */
internal fun phoneText(clip: ClipData?, latin1: Boolean): ByteArray? {
    if (clip == null || clip.itemCount != 1 || !plainClip(clip.description)) return null
    val item = clip.getItemAt(0)
    if (item.intent != null || item.uri != null || item.htmlText != null) return null
    val value = item.text as? String ?: return null
    if (!validClipboardText(value,latin1)) return null
    val start = value.trimStart()
    if (listOf("content:", "file:", "intent:", "android.resource:").any { start.startsWith(it,true) }) return null
    return value.encodeToByteArray()
}

/** Check metadata before fetching the clip, then check the actual item again in case it changed. */
internal fun plainClip(description: ClipDescription?): Boolean {
    if (description == null || description.mimeTypeCount != 1 ||
        description.getMimeType(0) != ClipDescription.MIMETYPE_TEXT_PLAIN ||
        Build.VERSION.SDK_INT >= 31 && description.isStyledText) return false
    val extras = description.extras
    return extras?.containsKey(SENSITIVE) != true || !extras.getBoolean(SENSITIVE,true)
}

internal fun remoteText(bytes: ByteArray, latin1: Boolean): String? {
    if (bytes.size !in 1..16_384) return null
    return try {
        bytes.decodeToString(throwOnInvalidSequence = true).takeIf { validClipboardText(it,latin1) }
    } catch (_: CharacterCodingException) { null }
}
