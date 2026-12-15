package dev.serverlauncher.data

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import uniffi.server_launcher_core.DeviceBackup
import uniffi.server_launcher_core.deviceBackups
import uniffi.server_launcher_core.exportArchive
import uniffi.server_launcher_core.snapshotIfDue

private const val documentLimit = 16 * 1024 * 1024
private const val chunkSize = 8192

internal suspend fun archiveGuard(current: () -> Boolean): () -> Unit {
    val job = currentCoroutineContext()
    return {
        job.ensureActive()
        if (!current()) throw CancellationException("Archive request retired")
    }
}

/** Bound streaming providers without trusting any reported document length. */
private inline fun readChunks(
    input: InputStream, limit: Int, guard: () -> Unit, consume: (ByteArray, Int, Int) -> Unit
): Int {
    require(limit in 1..documentLimit)
    guard()
    val chunk = ByteArray(chunkSize)
    var offset = 0
    while (true) {
        val count = input.read(chunk, 0, minOf(chunk.size, limit - offset + 1))
        guard()
        if (count == -1 && offset > 0) return offset
        if (count !in 1..minOf(chunk.size, limit - offset)) throw IOException("Invalid archive size")
        consume(chunk, count, offset)
        offset += count
    }
}

internal fun boundedArchive(input: InputStream, limit: Int = documentLimit, guard: () -> Unit = {}): ByteArray {
    val bytes = ByteArrayOutputStream()
    readChunks(input, limit, guard) { chunk, count, _ -> bytes.write(chunk, 0, count) }
    return bytes.toByteArray()
}

/** Compare only ciphertext. The original archive is already resident. */
internal fun verifyArchive(input: InputStream, expected: ByteArray, guard: () -> Unit = {}) {
    val size = readChunks(input, expected.size, guard) { chunk, count, offset ->
        for (i in 0 until count) {
            if (chunk[i] != expected[offset + i]) throw IOException("Document verification failed")
        }
    }
    if (size != expected.size) throw IOException("Incomplete document")
}

/** Avoid saving a password String, and retire mutable UTF-8 copies even on cancellation. */
internal suspend fun <T> withVaultPassword(text: CharSequence, block: suspend (ByteArray) -> T): T {
    require(text.length <= 512 && text.none { it.isISOControl() })
    val first = text.indexOfFirst { !it.isWhitespace() }
    val end = text.indexOfLast { !it.isWhitespace() } + 1
    require(first >= 0 && Character.codePointCount(text, first, end) >= 12)
    val buffer = ByteBuffer.allocate(512)
    val bytes = try {
        val encoder = Charsets.UTF_8.newEncoder()
        require(encoder.encode(CharBuffer.wrap(text), buffer, true).isUnderflow)
        require(encoder.flush(buffer).isUnderflow)
        buffer.array().copyOf(buffer.position())
    } finally {
        buffer.array().fill(0)
    }
    return try {
        block(bytes)
    } finally {
        bytes.fill(0)
    }
}

private fun checkedDocument(uri: Uri): Uri {
    require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
    return uri
}

private fun Context.archiveInput(uri: Uri) =
    contentResolver.openInputStream(checkedDocument(uri))
        ?: throw IOException("Cannot read document")

internal fun writeArchive(output: OutputStream, bytes: ByteArray, guard: () -> Unit) {
    guard()
    for (offset in bytes.indices step chunkSize) {
        output.write(bytes, offset, minOf(chunkSize, bytes.size - offset))
        guard()
    }
}

internal suspend fun Context.exportVaultDocument(
    uri: Uri, password: ByteArray, identities: Boolean, current: () -> Boolean
) = withContext(Dispatchers.IO) {
    val guard = archiveGuard(current)
    guard()
    val selected = checkedDocument(uri)
    val sealed = try { exportArchive(password, identities) } finally { password.fill(0) }
    guard()
    contentResolver.openOutputStream(selected, "wt")?.use { writeArchive(it, sealed, guard) }
        ?: throw IOException("Cannot write document")
    guard()
    archiveInput(selected).use { verifyArchive(it, sealed, guard) }
}

/** Read only ciphertext from a possibly slow provider before materializing a password. */
internal suspend fun Context.readVaultDocument(uri: Uri, current: () -> Boolean): ByteArray =
    withContext(Dispatchers.IO) {
        val guard = archiveGuard(current)
        guard()
        archiveInput(uri).use { boundedArchive(it, guard = guard) }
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
