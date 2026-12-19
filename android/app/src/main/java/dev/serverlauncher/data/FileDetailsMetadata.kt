package dev.serverlauncher.data

import uniffi.server_launcher_core.EntryKind

internal enum class FileDetailsType { Regular, MarkdownByName, Directory, Symlink, Unspecified }

internal fun fileDetailsType(kind: EntryKind,name: String): FileDetailsType = when (kind) {
    EntryKind.FILE -> {
        val separator = name.lastIndexOf('.')
        val extension = if (separator > 0) name.substring(separator + 1) else ""
        if (extension.equals("md",ignoreCase = true) || extension.equals("markdown",ignoreCase = true))
            FileDetailsType.MarkdownByName
        else FileDetailsType.Regular
    }
    EntryKind.DIRECTORY -> FileDetailsType.Directory
    EntryKind.LINK -> FileDetailsType.Symlink
    EntryKind.OTHER -> FileDetailsType.Unspecified
}

internal data class FileModeDisplay(val symbolic: String,val octal: String)

/** The SFTP read removes file-type bits. These are reported mode bits, not effective ACL access. */
internal fun fileModeDisplay(mode: UInt?): FileModeDisplay? {
    if (mode == null || mode > 0x0fffu) return null
    fun has(bit: Int) = (mode and (1u shl bit)) != 0u
    val symbolic = buildString(capacity = 9) {
        for (group in 0..2) {
            val execute = 6 - 3 * group
            append(if (has(execute + 2)) 'r' else '-')
            append(if (has(execute + 1)) 'w' else '-')
            append(if (has(11 - group)) {
                if (group == 2) if (has(execute)) 't' else 'T'
                else if (has(execute)) 's' else 'S'
            } else if (has(execute)) 'x' else '-')
        }
    }
    return FileModeDisplay(symbolic,mode.toString(8).padStart(4,'0'))
}
