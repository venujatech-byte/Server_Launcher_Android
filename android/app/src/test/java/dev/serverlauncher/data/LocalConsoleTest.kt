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
            val plan = checkNotNull(ShellAdmission(SHELL_CONSOLE).claim(SHELL_CONSOLE, line))
            assertEquals(listOf("/system/bin/toybox") + args, plan.argv)
            assertNull(plan.input)
        }
    }

    @Test fun unknownGrammarOrModeCannotFallBackToLegacyShell() {
        val console = ShellAdmission(SHELL_CONSOLE)
        for (line in listOf("", " id", "id ", "ID", "id -u", "pwd /", "uname  -a",
            "id\npwd", "pwd; id", "uname | id", "uptime &", "/system/bin/id")) {
            assertFalse(validLocalConsoleCommand(line))
            assertNull(console.claim(SHELL_CONSOLE, line))
        }
        assertNull(console.claim(SHELL_LEGACY, "id"))
        assertNull(console.claim(99, "id"))
        assertNull(ShellAdmission(99).claim(99, "id"))
        assertNull(ShellAdmission(SHELL_LEGACY).claim(SHELL_CONSOLE, "id"))
        assertEquals(listOf("/system/bin/toybox", "id"), console.claim(SHELL_CONSOLE, "id")?.argv)
    }

    @Test fun oneProcessPerAdmissionAndLegacyStdinStaysSeparate() {
        val original = "printf '%s' hello | wc -c"
        val legacy = ShellAdmission(SHELL_LEGACY)
        assertEquals(ShellInvocation(listOf("/system/bin/sh", "-s"), original),
            legacy.claim(SHELL_LEGACY, original))
        assertNull(legacy.claim(SHELL_LEGACY, "id"))

        val console = ShellAdmission(SHELL_CONSOLE)
        assertNotNull(console.claim(SHELL_CONSOLE, "id"))
        assertNull(console.claim(SHELL_CONSOLE, "pwd"))
        assertNotNull(ShellAdmission(SHELL_CONSOLE).claim(SHELL_CONSOLE, "pwd"))
    }
}
