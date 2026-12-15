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
            source.replace("8080", "\"8080\""), source.replace("8080", "8080.0"),
            source.replace("8080", "8.08e3"), source.replace("8080", "8080,\"port\":9000"),
            source.replace("8080", "true"), source.replace("8080", "8080,\"na\\u006de\":\"duplicate\""),
            source.replace("Reports", "a\\u202eb"), source.replace("Reports", "é".repeat(51)),
            source.replace("\"Reports\"", "null"), source.replace(",\"port\":8080", ""),
            source.replace("Reports", "bad\\nname"), source.replace("Reports", " "),
            source.replace("}", ""","password":"discard"}""")).forEach {
            assertThrows(IllegalArgumentException::class.java) { parseProjectFile(it) }
        }
    }

    @Test fun templatesStayOnLoopbackWithAnExactCanonicalPort() {
        assertEquals("python3 -m http.server 80 --bind 127.0.0.1", loopbackLaunch("00080"))
        assertEquals("python3 -m http.server 65535 --bind 127.0.0.1", loopbackLaunch("65535"))
        listOf("", "-1", "0", "65536", "+80", "80 ", "1;ls", "123456", "80\n").forEach {
            assertNull(loopbackLaunch(it))
        }
        assertTrue(projectNameValid("é".repeat(50)))
        assertFalse(projectNameValid("unpaired\uD834"))
    }
}
