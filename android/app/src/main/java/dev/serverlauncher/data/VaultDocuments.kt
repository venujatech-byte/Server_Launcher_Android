package dev.serverlauncher.data

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import uniffi.server_launcher_core.ArchiveReview
import uniffi.server_launcher_core.DeviceBackup
import uniffi.server_launcher_core.deviceBackups
import uniffi.server_launcher_core.exportArchive
import uniffi.server_launcher_core.inspectArchive
import uniffi.server_launcher_core.snapshotIfDue

private const val documentLimit = 16 * 1024 * 1024

/** Read even streaming document providers without trusting a reported size. */
internal fun boundedArchive(input: InputStream, limit: Int = documentLimit): ByteArray {
    require(limit in 1..documentLimit)
    val bytes = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (true) {
        val count = input.read(chunk, 0, minOf(chunk.size, limit - bytes.size() + 1))
        if (count < 0) break
        if (count == 0 || count > limit - bytes.size()) throw IOException("Invalid archive size")
        bytes.write(chunk, 0, count)
    }
    if (bytes.size() == 0) throw IOException("Empty document")
    return bytes.toByteArray()
}

/** Avoid saving a password String, and retire mutable UTF-8 copies even on cancellation. */
internal suspend fun <T> withVaultPassword(text: CharSequence, block: suspend (ByteArray) -> T): T {
    require(text.length <= 512 && text.none { it.isISOControl() })
    val first = text.indexOfFirst { !it.isWhitespace() }
    val end = text.indexOfLast { !it.isWhitespace() } + 1
    require(first >= 0 && Character.codePointCount(text, first, end) >= 12)
    val buffer = ByteBuffer.allocate(512)
    try {
        val encoder = Charsets.UTF_8.newEncoder()
        require(encoder.encode(CharBuffer.wrap(text), buffer, true).isUnderflow)
        require(encoder.flush(buffer).isUnderflow)
        val bytes = buffer.array().copyOf(buffer.position())
        return try {
            block(bytes)
        } finally {
            bytes.fill(0)
        }
    } finally {
        buffer.array().fill(0)
    }
}

private fun checkedDocument(uri: Uri): Uri {
    require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
    return uri
}

private fun Context.readArchive(uri: Uri) =
    contentResolver.openInputStream(checkedDocument(uri))?.use { boundedArchive(it) }
        ?: throw IOException("Cannot read document")

internal suspend fun Context.exportVaultDocument(uri: Uri, password: ByteArray, identities: Boolean) =
    withContext(Dispatchers.IO) {
        val selected = checkedDocument(uri)
        val sealed = exportArchive(password, identities)
        currentCoroutineContext().ensureActive()
        contentResolver.openOutputStream(selected, "wt")?.use { it.write(sealed) }
            ?: throw IOException("Cannot write document")
        currentCoroutineContext().ensureActive()
        if (!MessageDigest.isEqual(sealed, readArchive(selected))) {
            throw IOException("Document verification failed")
        }
    }

internal suspend fun Context.reviewVaultDocument(
    uri: Uri, password: ByteArray, identities: Boolean
): ArchiveReview = withContext(Dispatchers.IO) {
    val sealed = readArchive(uri)
    currentCoroutineContext().ensureActive()
    inspectArchive(sealed, password, identities)
}

internal data class VaultHistory(
    val automatic: Boolean = false,
    val failed: Boolean = false,
    val copies: List<DeviceBackup> = emptyList()
)

// Only non-sensitive scheduling flags. Rust keeps authenticated copies beside
// the active vault in noBackupFilesDir, not in exported documents or preferences.
private val Context.backupOptions
    get() = applicationContext.getSharedPreferences("vault-copy-schedule", Context.MODE_PRIVATE)

internal suspend fun Context.vaultHistory(): VaultHistory = withContext(Dispatchers.IO) {
    VaultHistory(backupOptions.getBoolean("daily", false),
        backupOptions.getBoolean("failed", false), deviceBackups())
}

internal suspend fun Context.setVaultCopies(enabled: Boolean) = withContext(Dispatchers.IO) {
    if (enabled) snapshotIfDue()
    check(backupOptions.edit().putBoolean("daily", enabled).putBoolean("failed", false).commit())
}

/** Call after a successful vault open. A missed copy must not block startup. */
suspend fun maybeCreateDeviceBackup(context: Context) = withContext(Dispatchers.IO) {
    val options = context.backupOptions
    val failed = try {
        if (!options.getBoolean("daily", false)) return@withContext
        snapshotIfDue()
        false
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        true
    }
    options.edit().putBoolean("failed", failed).apply()
}
