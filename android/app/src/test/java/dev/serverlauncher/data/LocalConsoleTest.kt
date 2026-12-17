package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class LocalConsoleTest {
    @Test fun eachCommandIsAnExactFixedToyboxInvocationWithoutStdin() {
        val expected = mapOf(
            "id" to listOf("id"),
            "pwd" to listOf("pwd"),
            "uname" to listOf("uname"),
            "uname -a" to listOf("uname", "-a"),
            "uptime" to listOf("uptime"),
        )
        for ((line, args) in expected) {
            assertTrue(validLocalConsoleCommand(line))
            assertEquals(listOf("/system/bin/toybox") + args, ShellAdmission().claim(SHELL_CONSOLE, line))
        }
    }

    @Test fun unknownGrammarOrModeCannotFallBackToLegacyShell() {
        val console = ShellAdmission()
        for (line in listOf("", " id", "id ", "ID", "id -u", "pwd /", "uname  -a",
            "id\npwd", "pwd; id", "uname | id", "uptime &", "/system/bin/id")) {
            assertFalse(validLocalConsoleCommand(line))
            assertNull(console.claim(SHELL_CONSOLE, line))
        }
        assertNull(console.claim(0, "id"))
        assertNull(console.claim(99, "id"))
        assertEquals(listOf("/system/bin/toybox", "id"), console.claim(SHELL_CONSOLE, "id"))
    }

    @Test fun eachBindingCanAdmitOnlyOneFixedCommand() {
        val console = ShellAdmission()
        assertNotNull(console.claim(SHELL_CONSOLE, "id"))
        assertNull(console.claim(SHELL_CONSOLE, "pwd"))
        assertNotNull(ShellAdmission().claim(SHELL_CONSOLE, "pwd"))
    }
}
