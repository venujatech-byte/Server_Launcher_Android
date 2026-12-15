package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class ProjectFilesTest {
    @Test fun unknownIsNotStopped() {
        val unknown: Set<Int>? = null
        assertEquals(PortState.Unknown, unknown.portState(8080))
        assertEquals(PortState.Quiet, emptySet<Int>().portState(8080))
        assertEquals(PortState.Listening, setOf(8080).portState(8080))
    }

    @Test fun findPortNameAndFolder() {
        assertTrue(portMatches(8080, "80"))
        assertTrue(portMatches(443, "  ADMIN ", "admin dashboard", "reports"))
        assertTrue(portMatches(443, "reports", "abc", "old/reports"))
        assertFalse(portMatches(443, "442", "abc"))
    }

    @Test fun documentLimitCountsBytesNotCharacters() {
        assertEquals("é", "é".byteInputStream().readBoundedUtf8(2))
        assertThrows(IllegalArgumentException::class.java) { "é".byteInputStream().readBoundedUtf8(1) }
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            byteArrayOf(0xc0.toByte(), 0xff.toByte()).inputStream().readBoundedUtf8(10)
        }
        assertEquals("abc", "\uFEFFabc".byteInputStream().readBoundedUtf8(6))
    }

    @Test fun importingDoesNotCoercePortsOrSilentlyDropFields() {
        val source = """{"name":"Reports","port":8080,"cwd":"reports","command":"npm start"}"""
        assertEquals("Reports", parseProjectFile(source).name)
        listOf(source.replace("8080", "65536"), source.replace("8080", "0"),
            source.replace("Reports", "bad\\nname"), source.replace("Reports", " "),
            source.replace("}", ""","password":"discard"}""")).forEach {
            assertThrows(IllegalArgumentException::class.java) { parseProjectFile(it) }
        }
    }
}
