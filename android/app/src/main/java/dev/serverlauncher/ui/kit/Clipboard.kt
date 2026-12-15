package dev.serverlauncher.ui.kit

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle

/** Called only after an explicit copy action. Suppressing previews does not restrict other readers. */
internal fun Context.copySensitive(label: String, value: String): Boolean {
    if (value.isEmpty()) return false
    return try {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return false
        val clip = ClipData.newPlainText(label, value)
        clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        clipboard.setPrimaryClip(clip)
        true
    } catch (_: RuntimeException) { false }
}
