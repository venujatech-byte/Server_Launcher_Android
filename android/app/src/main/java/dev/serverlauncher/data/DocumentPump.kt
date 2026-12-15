package dev.serverlauncher.data

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible

// Keep this aligned with the native SFTP block limit. No whole-document or text conversion.
internal const val FILE_BLOCK_SIZE = 32 * 1024

/** Provider names are untrusted; one approved label is one remote path component. */
internal fun validFileName(name: String): Boolean =
    name.isNotBlank() && name != "." && name != ".." && name.length <= 255 &&
        name.toByteArray().size <= 255 && name.toByteArray().toString(Charsets.UTF_8) == name &&
        name.none { it == '/' || it == '\\' || it.isISOControl() ||
            it == '\u061c' || it in '\u200b'..'\u200f' || it in '\u2028'..'\u202e' ||
            it in '\u2066'..'\u2069' || it == '\ufeff' }

internal fun parentFolder(path: String): String? =
    if (path == "/" || !path.startsWith('/')) null else path.substringBeforeLast('/').ifEmpty { "/" }

internal fun childPath(folder: String, name: String): String {
    require(folder.startsWith('/') && validFileName(name))
    return folder.trimEnd('/') + "/" + name
}

private fun advance(total: ULong, count: Int, expected: ULong?): ULong {
    if (count !in 1..FILE_BLOCK_SIZE) throw IOException()
    val next = total + count.toULong()
    if (next < total || expected != null && next > expected) throw IOException()
    return next
}

internal suspend fun sendBlocks(
    input: InputStream, expected: ULong?, send: suspend (ByteArray) -> Unit, progress: suspend (ULong) -> Unit,
): ULong {
    val buffer = ByteArray(FILE_BLOCK_SIZE)
    var total = 0uL
    while (true) {
        currentCoroutineContext().ensureActive()
        val length = runInterruptible { input.read(buffer) }
        if (length == -1) break
        val next = advance(total, length, expected)
        currentCoroutineContext().ensureActive()
        send(buffer.copyOf(length))
        total = next
        progress(total)
    }
    if (expected != null && total != expected) throw IOException()
    return total
}

internal suspend fun receiveBlocks(
    output: OutputStream, expected: ULong?, receive: suspend () -> ByteArray, progress: suspend (ULong) -> Unit,
): ULong {
    var total = 0uL
    while (true) {
        currentCoroutineContext().ensureActive()
        val block = receive()
        if (block.isEmpty()) break
        val next = advance(total, block.size, expected)
        currentCoroutineContext().ensureActive()
        runInterruptible { output.write(block) }
        total = next
        progress(total)
    }
    if (expected != null && total != expected) throw IOException()
    runInterruptible { output.flush() }
    return total
}
