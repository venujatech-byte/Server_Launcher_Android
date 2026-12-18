package dev.serverlauncher.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A bounded, single regular file only; no shell, local staging, or extraction. */
internal const val FILE_ZIP_LIMIT = 1048576uL

// Also reject a Windows drive/stream separator in a portable archive entry.
internal fun zipEntryNameAllowed(name: String) = validFileName(name) && ':' !in name

private class ArchiveBytes : ByteArrayOutputStream(4096) {
    fun wipe() { buf.fill(0) }
}

internal suspend fun reviewedZip(
    name: String, expected: ULong, read: suspend () -> ByteArray, progress: suspend (ULong) -> Unit,
): ByteArray {
    if (!zipEntryNameAllowed(name) || expected > FILE_ZIP_LIMIT) throw IOException()
    val memory = ArchiveBytes()
    try {
        ZipOutputStream(memory).use { zip ->
            // Stable DOS epoch, no source host metadata or absolute names.
            zip.putNextEntry(ZipEntry(name).apply { time = 315576000000L })
            var done = 0uL
            var blocks = 0
            while (true) {
                val block = read()
                if (block.isEmpty()) break
                try {
                    val next = done + block.size.toULong()
                    if (++blocks > 256 || block.size > FILE_BLOCK_SIZE || next > expected) throw IOException()
                    zip.write(block)
                    done = next
                    progress(done)
                } finally { block.fill(0) }
            }
            if (done != expected) throw IOException()
            zip.closeEntry()
        }
        if (memory.size().toULong() > FILE_ZIP_LIMIT + FILE_BLOCK_SIZE.toULong()) throw IOException()
        return memory.toByteArray()
    } finally { memory.wipe() }
}
