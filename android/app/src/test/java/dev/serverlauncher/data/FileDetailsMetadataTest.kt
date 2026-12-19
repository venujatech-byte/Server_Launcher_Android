package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.EntryKind

class FileDetailsMetadataTest {
    @Test fun kindIsAuthoritativeAndMarkdownIsOnlyARegularFileNameHint() {
        for (name in listOf("README.md","support.MarkDown","Manual.MD"))
            assertEquals(FileDetailsType.MarkdownByName,fileDetailsType(EntryKind.FILE,name))
        for (name in listOf("README",".md","note.md.exe","readme.md ","note.md~"))
            assertEquals(FileDetailsType.Regular,fileDetailsType(EntryKind.FILE,name))
        assertEquals(FileDetailsType.Directory,fileDetailsType(EntryKind.DIRECTORY,"folder.md"))
        assertEquals(FileDetailsType.Symlink,fileDetailsType(EntryKind.LINK,"link.md"))
        assertEquals(FileDetailsType.Unspecified,fileDetailsType(EntryKind.OTHER,"notes.md"))
    }

    @Test fun modesPreservePermissionTripletsAndTheFullReportedOctalValue() {
        for ((raw,symbolic) in mapOf(
            "0000" to "---------",
            "0644" to "rw-r--r--",
            "0751" to "rwxr-x--x",
            "0777" to "rwxrwxrwx",
            "4755" to "rwsr-xr-x",
            "4644" to "rwSr--r--",
            "2755" to "rwxr-sr-x",
            "2644" to "rw-r-Sr--",
            "1777" to "rwxrwxrwt",
            "1644" to "rw-r--r-T",
            "7777" to "rwsrwsrwt",
        )) assertEquals(raw,FileModeDisplay(symbolic,raw),fileModeDisplay(raw.toUInt(8)))
    }

    @Test fun missingOrUnexpectedBitsAreNotDisplayedAsAnAllDeniedMode() {
        assertNull(fileModeDisplay(null))
        assertNull(fileModeDisplay("100644".toUInt(8)))
        assertNull(fileModeDisplay(UInt.MAX_VALUE))
        assertEquals(FileModeDisplay("---------","0000"),fileModeDisplay(0u))
    }
}
