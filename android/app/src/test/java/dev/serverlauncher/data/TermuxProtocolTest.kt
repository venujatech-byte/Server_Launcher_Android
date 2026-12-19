package dev.serverlauncher.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TermuxProtocolTest {
    private fun result(
        out: String = "launcher-ok\n", error: String? = "", err: Int? = -1, exit: Int? = 0,
        outLength: String? = out.length.toString(), errLength: String? = error.orEmpty().length.toString(),
    ) = decodeTermuxResult(err, exit, out, error, outLength, errLength)

    @Test fun argumentsRemainDataEvenAfterCallerMutation() {
        val args = mutableListOf("a b", "x,y", "\"", "a\nb", "$(uname)", "", "東京")
        val request = TermuxRequest("printf", args, workingDirectory = "My projects/東京")
        val original = args.toList()
        args.clear()
        assertNull(request.validationError)
        assertEquals(original, request.argv)
        assertEquals(TERMUX_BIN + "printf", request.path)
        assertEquals("$TERMUX_HOME/My projects/東京", request.workdir)
        assertTrue(request.review.contains("Argument 4: \"a\\nb\""))
        assertTrue(request.review.contains("Argument 6: \"\""))
    }

    @Test fun profileWrapPreservesInputAndDirectory() {
        val input = "printf '%s' \"Hello\"\n"
        val request = TermuxRequest("sh", stdin = input, distro = "debian-12", workingDirectory = "code/web")
        assertNull(request.validationError)
        assertEquals(TERMUX_BIN + "proot-distro", request.path)
        assertEquals(TERMUX_HOME, request.workdir)
        assertEquals(listOf("login", "debian-12", "--user", "root", "--", "/bin/sh", "-c",
            "cd -P \"\$0\" && exec \"\$@\"", "/root/code/web", "sh"), request.argv)
        assertEquals(input, request.stdin)
        assertTrue(request.review.endsWith(input))
        assertFalse(request.toString().contains(input))
        assertNotNull(TermuxRequest("sh", stdin = input, interactive = true).validationError)
    }

    @Test fun directoryAndArgumentsAreNeverShellSource() {
        val folder = "apps/it's \$(pwd)"
        val request = TermuxRequest("printf", listOf("%s", "x;y", ""), distro = "demo", workingDirectory = folder)
        assertNull(request.validationError)
        assertEquals(listOf("/root/$folder", "printf", "%s", "x;y", ""), request.argv.takeLast(5))
        assertEquals("cd -P \"\$0\" && exec \"\$@\"", request.argv[7])
        assertEquals("sh -c 'cd -P \"\$0\" && exec \"\$@\"' '/root/apps/it'\\''s \$(pwd)' printf '%s' 'x;y' ''",
            reviewedLine("sh", request.argv.drop(6)))
    }

    @Test fun onlyAnExplicitGuestFolderOverridesGuestHome() {
        for (choice in listOf(null, "")) {
            val guest = TermuxRequest("pwd", distro = "alpine", workingDirectory = choice)
            assertEquals(listOf("login", "alpine", "--user", "root", "--", "pwd"), guest.argv)
            assertTrue(guest.review.contains("Guest folder: Guest home"))
            val direct = TermuxRequest("pwd", workingDirectory = choice)
            assertEquals(TERMUX_HOME, direct.workdir)
            assertTrue(direct.argv.isEmpty())
        }
        val explicit = TermuxRequest("pwd", distro = "alpine", workingDirectory = "/root")
        assertEquals(listOf("/root", "pwd"), explicit.argv.takeLast(2))
        assertTrue(explicit.argv.contains("/bin/sh"))
    }

    @Test fun malformedProgramsDirectoriesAndAliasesAreRejected() {
        for (program in listOf("", "-x", "sh -c", "../sh", "/bin/ls", TERMUX_BIN + "../bin/sh")) {
            assertNotNull(program, TermuxRequest(program).validationError)
        }
        for (cwd in listOf(".", "/root", "/sdcard", "a//b", "a/..", "../etc", "$TERMUX_HOME/../etc", "a\nb")) {
            assertNotNull(cwd, TermuxRequest("ls", workingDirectory = cwd).validationError)
        }
        for (alias in listOf("--foo", "", "a/b", "a b", ".user", "débían", "a".repeat(256))) {
            assertNotNull(alias, TermuxRequest("ls", distro = alias).validationError)
        }
        assertNull(TermuxRequest(TERMUX_BIN + "ls", workingDirectory = TERMUX_HOME).validationError)
    }

    @Test fun invalidAndOversizePayloadsNeverDispatch() {
        for (invalid in listOf("a\u0000b", "\ud800", "x\u202ey", "\udb40\udc01", "東京".repeat(18000))) {
            assertNotNull(TermuxRequest("cat", listOf(invalid)).validationError)
            assertNotNull(TermuxRequest("cat", stdin = invalid).validationError)
        }
        assertNotNull(TermuxRequest("cat", List(257) { "" }).validationError)
        assertNotNull(TermuxRequest("sh", stdin = "").validationError)
    }

    @Test fun onlyRealProtocolSuccessVerifiesTheProbe() {
        assertTrue(result().verifiesLink())
        assertTrue(result("launcher-ok").verifiesLink())
        assertFalse(result(err = 0).successful)
        assertFalse(result(err = null).successful)
        assertFalse(result(exit = null).successful)
        assertFalse(result(exit = 1).successful)
        assertFalse(result(error = "warn").verifiesLink())
        assertFalse(result("prefixlauncher-ok").verifiesLink())
        assertFalse(result(outLength = null).successful)
        assertFalse(result(errLength = "oops").successful)
        assertFalse(result(outLength = "1").successful)
        assertFalse(decodeTermuxResult(-1, 0, null, "", "0", "0").successful)
    }

    @Test fun standardTermux1183UsesJavaStringLengthsAndTwoSeparateCodes() {
        assertTrue(decodeTermuxResult(-1, 0, "launcher-ok\n", "", "12", "0").verifiesLink())
        val reply = decodeTermuxResult(-1, 0, "🍊", "ü", "2", "1")
        assertTrue(reply.successful)
        assertFalse(reply.truncated)
        assertFalse(decodeTermuxResult(-1, 1, "launcher-ok\n", "", "12", "0").verifiesLink())
        assertFalse(decodeTermuxResult(-1, 0, "launcher-ok\n", "", "11", "0").verifiesLink())
        assertFalse(decodeTermuxResult(-1, 0, "launcher-ok\n", "", "12", null).verifiesLink())
    }

    @Test fun onlyAnEmptyPreExecutionFileErrorCanSuggestSetup() {
        val missing = decodeTermuxResult(150, null, "", "", "0", "0", "private path")
        assertTrue(missing.fileMissing)
        assertFalse(missing.policyDenied || missing.successful)
        assertFalse(missing.message.orEmpty().contains("private"))
        assertFalse(decodeTermuxResult(-1, 150, "", "", "0", "0").fileMissing)
        assertFalse(decodeTermuxResult(150, 0, "", "", "0", "0").fileMissing)
        assertFalse(decodeTermuxResult(150, null, "x", "", "1", "0").fileMissing)
        assertFalse(decodeTermuxResult(150, null, "", "", null, "0").fileMissing)
    }

    @Test fun onlyThePolicyFailureIsDescribedAsBlockedExternalCommands() {
        val policy = "RunCommandService requires `allow-external-apps` property to be set to `true` in `~/.termux/termux.properties` file."
        val blocked = decodeTermuxResult(2, null, "", "", "0", "0", policy)
        assertFalse(blocked.successful)
        assertTrue(blocked.policyDenied)
        assertTrue(blocked.message.orEmpty().contains("termux-reload-settings"))
        assertFalse(blocked.message.orEmpty().contains("RunCommandService"))
        for (code in listOf(1, 2, 150)) {
            val other = decodeTermuxResult(code, null, "", "", "0", "0", "Missing private executable: allow-external-apps")
            assertFalse(other.successful || other.policyDenied)
            assertEquals(code == 150, other.fileMissing)
            assertTrue(other.message.orEmpty().startsWith("Termux error $code."))
            assertFalse(other.message.orEmpty().contains("allow-external-apps"))
            assertFalse(other.message.orEmpty().contains("private"))
        }
    }

    @Test fun commandFailuresKeepBothStreamsButNotAFalseSuccess() {
        val r = result("stdout", "stderr", exit = 42)
        assertEquals("stdout", r.stdout)
        assertEquals("stderr", r.stderr)
        assertEquals(42, r.exitCode)
        assertFalse(r.successful)
        assertNull(r.message)
        val internal = result("discard me", err = 1)
        assertNotNull(internal.message)
        assertTrue(internal.stdout.isEmpty())
    }

    @Test fun installedGuestsMatchOneAsciiComponentAndKeepTheInventoryCap() {
        val usable = listOf(64, 65, 250).map { "a".repeat(it) }
        val blocked = listOf(251, 255).map { "a".repeat(it) }
        val names = usable + blocked
        assertEquals(names, result(names.joinToString("\n")).installedProfiles())
        for (name in blocked) {
            val typed = TermuxRequest("sh", distro = name)
            val plan = TermuxRequest(TERMUX_BIN + "proot-distro", listOf("login", name, "--user", "root"))
            assertFalse(typed.claim())
            assertFalse(plan.claim())
        }
        for (name in usable) {
            val request = TermuxRequest("sh", listOf("-i"), distro = name)
            assertNull(request.validationError)
            assertEquals(listOf("login", name, "--user", "root", "--", "sh", "-i"), request.argv)
        }
        assertNull(result("debian\n" + "a".repeat(256)).installedProfiles())
        assertNull(result("debian\n..").installedProfiles())
        val full = (1..256).joinToString("\n") { "guest-$it" }
        assertEquals(256, result(full).installedProfiles()?.size)
        assertNull(result("$full\nextra").installedProfiles())
    }

    @Test fun truncationCannotFabricateAccessOrAProfile() {
        assertTrue(result(outLength = "9999").truncated)
        assertFalse(result(outLength = "9999").verifiesLink())
        assertFalse(result(errLength = "1").verifiesLink())
        assertNull(result("debian", outLength = "9").installedProfiles())
        assertNull(result("debian\n--help\n").installedProfiles())
        assertEquals(emptyList<String>(), result("").installedProfiles())
        assertEquals(listOf("alpine", "debian", "my-Ubuntu_1.2"),
            result("debian\nalpine\ndebian\nmy-Ubuntu_1.2\n").installedProfiles())
    }

    @Test fun aReviewedRequestCanOnlyBeDispatchedOnce() {
        val request = TermuxRequest("echo", listOf("hello"))
        val accepted = (1..32).toList().parallelStream().filter { request.claim() }.count()
        assertEquals(1L, accepted)
        assertFalse(request.claim())
        assertFalse(TermuxRequest("../echo").claim())
        assertTrue(TermuxRequest("echo", listOf("hello")).claim())
    }

    @Test fun callbacksAreSingleUseAndCorrelated() = runBlocking {
        val a = TermuxCallbacks.register("a")
        val b = TermuxCallbacks.register("b")
        TermuxCallbacks.deliver("b") { result("second") }
        assertFalse(a.isCompleted)
        assertEquals("second", b.await().stdout)
        TermuxCallbacks.deliver("b") { error("duplicate consumed") }
        TermuxCallbacks.withdraw("a")
        assertTrue(a.isCancelled)
        TermuxCallbacks.deliver("a") { error("retired consumed") }
        TermuxCallbacks.deliver("unregistered") { error("unknown consumed") }
    }

    @Test fun malformedCallbackCompletesAsFailure() = runBlocking {
        val pending = TermuxCallbacks.register("bad")
        TermuxCallbacks.deliver("bad") { throw IllegalArgumentException("bad input") }
        assertFalse(pending.await().successful)
    }
}
