package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class ApplicationsTest {
    @Test fun listsAreParsedWithoutAcceptingNoiseOrRemovedPackages() {
        val apt = parseApplications("apt", false, "zlib1g\t1.2\tamd64\tinstalled\n" +
            "removed\t1.0\tamd64\tconfig-files\nfoo;rm\t1\tarm\tinstalled\nabc\t2\tall\tinstalled\n")
        assertEquals(listOf("abc", "zlib1g"), apt.map { it.name })
        assertEquals("amd64", apt.last().arch)
        assertEquals("tmux", parseApplications("apt", true, "tmux - multiplexer").single().name)
        assertEquals("test.item", parseApplications("dnf", true, "Available Packages\ntest.item.x86_64 1.0 repo").single().name)
        assertEquals("x86_64", parseApplications("dnf", false, "tmux\t1.0\tx86_64").single().arch)
        assertEquals("git", parseApplications("pacman", true, "extra/git 2.51\n    Git tools").single().name)
        assertEquals("git", parseApplications("pacman", false, "git 2.51").single().name)
        assertEquals("demo", parseApplications("apk", false, "demo\n---\n").single().name)
    }

    @Test fun rejectsHiddenOrInvalidPackageMetadataAndBoundsLongCatalogRows() {
        for (hidden in listOf("\u0000", "\u001b", "\u202e", "\udb40\udc61", "\ud800", "\u2028")) {
            assertTrue(parseApplications("apt", false, "git\t1${hidden}2\tall\tinstalled").isEmpty())
            assertTrue(parseApplications("dnf", false, "git\t2\tarm${hidden}64").isEmpty())
        }
        val rows = "git - " + "word ".repeat(300) + "\n" + "too-long - " + "word ".repeat(500)
        assertEquals("git", parseApplications("apt", true, rows).single().name)
        assertTrue(parseApplications("apt", false, "git\t1\tall\tinstalled\textra").isEmpty())
    }

    @Test fun operationsDoNotAutoConfirmOrEscalate() {
        for (manager in packageManagers) for (operation in AppOperation.entries) {
            val name = if (operation == AppOperation.LIST) "" else "git"
            val request = localPackageRequest(manager, operation, name, "demo")
            assertNull(request.validationError)
            assertEquals(operation.changes, request.interactive)
            assertEquals(listOf("login", "demo"), request.argv.take(2))
            assertTrue(request.argv.none { it in setOf("-y", "--noconfirm", "--assume-yes", "--force", "sudo", "su", "sh", "-c") })
            assertNull(request.stdin)
            if (operation.changes) assertEquals("git", request.argv.last())
        }
        val list = localPackageRequest("apt", AppOperation.LIST, "", null)
        assertEquals(TERMUX_BIN + "dpkg-query", list.path)
        assertTrue(list.argv.last().contains("\${db:Status-Status}"))
        assertEquals(listOf("download", "git"), localPackageRequest("apt", AppOperation.DOWNLOAD, "git", null).argv)
    }

    @Test fun rejectsAmbiguityAndOptionInjection() {
        for (name in listOf("--force", "git -y", "git\nrm", "*", "../x", "a;b", "git+", "git-",
            "x=1", "1".repeat(191))) {
            assertThrows(IllegalArgumentException::class.java) { localPackageRequest("apt", AppOperation.INSTALL, name, null) }
        }
        for (query in listOf("", "-y", "git*", "foo.bar", "x".repeat(49))) {
            assertThrows(IllegalArgumentException::class.java) { localPackageRequest("apt", AppOperation.SEARCH, query, null) }
        }
        assertThrows(IllegalArgumentException::class.java) { localPackageRequest("apk", AppOperation.LIST, "", null) }
        assertThrows(IllegalArgumentException::class.java) { localPackageRequest("unknown", AppOperation.LIST, "", "test") }
    }
}
