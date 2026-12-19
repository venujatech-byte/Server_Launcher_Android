package dev.serverlauncher.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class FixedShellRunTest {
    @Test(timeout = 4_000) fun completedChildReturnsOutputAndExitOnce() = runBlocking {
        val tool = FakeTool("uid=99001 gid=99001")
        val shown = mutableListOf<ShellResult>()
        executeFixedShell({ tool },report = shown::add)
        assertEquals(listOf(ShellResult(ShellState.Finished,"uid=99001 gid=99001",0)),shown)
        assertTrue(tool.stdinClosed)
        assertEquals(1,tool.reads)
        assertEquals(0,tool.stops)
    }

    @Test(timeout = 4_000) fun reviewedIdReadsNumericIsolatedIdentityWithoutAnExecutable() = runBlocking {
        val command = checkNotNull(ShellAdmission().claim(SHELL_CONSOLE,"id"))
        val shown = mutableListOf<ShellResult>()
        executeLocalConsole(command,{ error("id must not start a process, even if Toybox is available") },
            { isolatedId(99042,99042,99042,99042,99042) },shown::add)
        assertEquals(listOf(ShellResult(ShellState.Finished,"uid=99042 gid=99042",0)),shown)
        assertEquals(ShellResult(ShellState.ToolUnavailable),isolatedId(99042,10001,10001,10001,10001))
        assertEquals(ShellResult(ShellState.ToolUnavailable),isolatedId(99042,99042,0,99042,99042))
        assertEquals("uid=99042 gid=99042 egid=99043",isolatedId(99042,99042,99042,99042,99043).text)
    }

    @Test(timeout = 4_000) fun ptyCheckCannotFallBackToACommandOrTheLauncherIdentity() = runBlocking {
        val admission = ShellAdmission()
        assertNull(admission.claim(SHELL_CONSOLE,"pty-check /dev/ptmx"))
        val tool = checkNotNull(admission.claim(SHELL_CONSOLE,"pty-check"))
        assertEquals(ConsoleTool.PtyCheck,tool)
        assertNull(tool.argv)
        assertNull(admission.claim(SHELL_CONSOLE,"pty-check"))
        val shown = mutableListOf<ShellResult>()
        executeLocalConsole(tool,{ error("PTY check must not start a subprocess") },
            { error("PTY check must not be substituted with an identity read") },shown::add)
        assertEquals(listOf(ShellResult(ShellState.ToolUnavailable)),shown)
        assertTrue(localPtyMessage(2).contains("PTY slave"))
        assertTrue(localPtyMessage(7).contains("No shell or package runtime was started"))
    }

    @Test fun ptyNativeLinkageFailureIsNotAProcessDenialOrAnUnansweredRequest() {
        val expected = ShellResult(ShellState.PtyNativeUnavailable)
        val sensitiveDetail = "fixture native error must never be shown"
        assertEquals(expected,runLocalPtyCheck({ true },{ throw UnsatisfiedLinkError(sensitiveDetail) }) {
            error("Do not inspect after failed native loading")
        })
        assertEquals(expected,runLocalPtyCheck({ true },{}) { throw UnsatisfiedLinkError(sensitiveDetail) })
        assertEquals(expected,shellReply(expected.state.replyCode,0,sensitiveDetail))
        assertEquals(ShellResult(ShellState.ToolUnavailable),shellReply(2,0,sensitiveDetail))
    }

    @Test fun ptyStillRequiresIsolationAndOnlyDuplexSuccessExitsZero() {
        val unavailable = ShellResult(ShellState.ToolUnavailable)
        var isolated = false
        assertEquals(unavailable,runLocalPtyCheck({ isolated },{ error("Must not load outside isolation") }) {
            error("Must not inspect outside isolation")
        })
        isolated = true
        assertEquals(unavailable,runLocalPtyCheck({ isolated },{ isolated = false }) {
            error("Must recheck isolation after loading")
        })
        assertEquals(unavailable,runLocalPtyCheck({ true },{ throw SecurityException("not an errno report") }) {
            error("Must not inspect after a rejected load")
        })
        for (stage in -1..8) {
            assertEquals(ShellResult(ShellState.Finished,localPtyMessage(stage),if (stage == 7) 0 else 1),
                runLocalPtyCheck({ true },{}) { stage })
        }
        assertTrue(localPtyMessage(3).contains("Data flow was not verified"))
        assertTrue(localPtyMessage(5).contains("input byte"))
        assertTrue(localPtyMessage(6).contains("output byte"))
        assertTrue(localPtyMessage(7).contains("both directions"))
    }

    @Test(timeout = 4_000) fun pipeProbeSendsTwoFixedLineRecordsAndReportsOnlyExpectedResponse() = runBlocking {
        val admission = ShellAdmission()
        assertNull(admission.claim(SHELL_CONSOLE,"pipe-check; id"))
        assertNull(admission.claim(SHELL_CONSOLE,"pipe-check with user input"))
        val tool = checkNotNull(admission.claim(SHELL_CONSOLE,"pipe-check"))
        assertEquals(ConsoleTool.PipeCheck,tool)
        assertNull(tool.argv)
        assertNull(admission.claim(SHELL_CONSOLE,"pipe-check"))
        val child = FakeTool("sl-pipe-ok\n")
        val shown = mutableListOf<ShellResult>()
        executeLocalConsole(tool,{ argv ->
            assertEquals(listOf("/system/bin/sh","-c"),argv.take(2))
            assertEquals(3,argv.size)
            child
        },{ error("Do not borrow launcher identity") },shown::add)
        assertEquals("sl-input-1\nsl-input-2\n",child.stdin)
        assertTrue(child.stdinClosed)
        assertEquals(1,child.reads)
        assertEquals(ShellState.Finished,shown.single().state)
        assertTrue(shown.single().text.contains("No interactive shell was opened"))
        assertFalse(shown.single().text.contains("sl-pipe-ok"))
    }

    @Test(timeout = 4_000) fun pipeProbeDoesNotLeakUnexpectedChildOutputOrRetryDeniedExec() = runBlocking {
        val shown = mutableListOf<ShellResult>()
        executeLocalConsole(ConsoleTool.PipeCheck,{ FakeTool("unexpected diagnostic") },
            { error("No other operation may run") },shown::add)
        var starts = 0
        executeLocalConsole(ConsoleTool.PipeCheck,{ starts++; throw IOException("raw device error") },
            { error("No other operation may run") },shown::add)
        assertEquals(1,starts)
        assertEquals(listOf(ShellResult(ShellState.ToolFailed),ShellResult(ShellState.ToolUnavailable)),shown)
    }

    @Test(timeout = 4_000) fun otherCommandsDoNotFallBackToAnIdReadWhenExecutionIsDenied() = runBlocking {
        val command = checkNotNull(ShellAdmission().claim(SHELL_CONSOLE,"pwd"))
        val shown = mutableListOf<ShellResult>()
        executeLocalConsole(command,{ argv ->
            assertEquals(listOf("/system/bin/toybox","pwd"),argv)
            throw IOException("synthetic isolated execution denial")
        },{ error("A different command must not be substituted") },shown::add)
        assertEquals(listOf(ShellResult(ShellState.ToolUnavailable)),shown)
    }

    @Test(timeout = 4_000) fun brokenInstallationDoesNotTryAnotherExecutable() = runBlocking {
        var starts = 0
        val shown = mutableListOf<ShellResult>()
        executeFixedShell({ starts++; throw IOException("fixture private detail") },report = shown::add)
        assertEquals(1,starts)
        assertEquals(listOf(ShellResult(ShellState.ToolUnavailable)),shown)
    }

    @Test(timeout = 4_000) fun silentChildStopsEvenThoughNoPipeBytesArrived() = runBlocking {
        val tool = FakeTool("",block = true)
        val shown = mutableListOf<ShellResult>()
        executeFixedShell({ tool },timeoutMs = 500,report = shown::add)
        assertTrue(tool.waiting.isCompleted)
        assertEquals(listOf(ShellResult(ShellState.ToolDeadline)),shown)
        assertEquals(0,tool.reads)
        assertFalse(tool.isAlive)
        assertEquals(1,tool.stops)
        assertNotEquals(Thread.currentThread(),tool.stopThread)
    }

    @Test(timeout = 4_000) fun retiringOwnerStopsChildWithoutAdoptingAnyResult() = runBlocking {
        val tool = FakeTool("",block = true)
        val shown = mutableListOf<ShellResult>()
        val job = launch { executeFixedShell({ tool },report = shown::add) }
        withTimeout(1_000) { tool.waiting.await() }
        job.cancelAndJoin()
        assertTrue(shown.isEmpty())
        assertEquals(0,tool.reads)
        assertEquals(1,tool.stops)
        assertFalse(tool.isAlive)
    }

    @Test(timeout = 4_000) fun lateNativeStartupIsRetiredBeforeReadingOrWaiting() = runBlocking {
        val tool = FakeTool("")
        val starting = CompletableDeferred<Unit>()
        val unblock = CountDownLatch(1)
        val outcome = CompletableDeferred<ShellResult>()
        val job = launch {
            executeFixedShell(start = {
                starting.complete(Unit)
                // Simulate a native spawn returning even though the JVM requested interruption.
                while (true) {
                    try { unblock.await(); break }
                    catch (_: InterruptedException) { /* Simulated noncooperative acquisition. */ }
                }
                tool
            },timeoutMs = 500) { check(outcome.complete(it)) }
        }
        try {
            withTimeout(1_500) {
                starting.await()
                assertEquals(ShellState.ToolDeadline,outcome.await().state)
            }
            assertTrue(job.isActive)
            assertFalse(tool.waiting.isCompleted)
        } finally { unblock.countDown() }
        job.join()
        assertFalse(tool.waiting.isCompleted)
        assertEquals(0,tool.reads)
        assertEquals(1,tool.stops)
    }

    @Test fun wireRepliesNeverAdoptMalformedOutputOrTerminalErrorsAsSuccess() {
        assertEquals(ShellResult(ShellState.Finished,"",0),shellReply(1,0,""))
        assertEquals(ShellResult(ShellState.Finished,"first",null),shellReply(1,-1,"first"))
        for ((exit,text) in listOf(256 to "bad", -2 to "bad", 0 to null, 0 to "a".repeat(SHELL_LIMIT+65)))
            assertEquals(ShellResult(ShellState.ToolFailed),shellReply(1,exit,text))
        assertEquals(ShellResult(ShellState.ToolFailed),shellReply(0,0,"not a valid reply"))
        assertEquals(ShellResult(ShellState.ToolDeadline),shellReply(4,0,"ignore this"))
    }

    private class FakeTool(val text: String, private val block: Boolean = false) : Process() {
        @Volatile private var active = true
        val waiting = CompletableDeferred<Unit>()
        var stdinClosed = false
        var stdin = ""
        var reads = 0
        var stops = 0
        var stopThread: Thread? = null

        override fun getOutputStream() = object : ByteArrayOutputStream() {
            override fun close() { stdin = toByteArray().decodeToString(); stdinClosed = true }
        }
        override fun getInputStream(): InputStream {
            check(!active) { "Reading a live silent process would block" }
            reads++
            return text.byteInputStream()
        }
        override fun getErrorStream() = error("Output and error are merged")
        override fun waitFor(): Int {
            waiting.complete(Unit)
            if (block) CountDownLatch(1).await() // Only an interrupt can wake this fake.
            active = false
            return 0
        }
        override fun exitValue(): Int = if (active) throw IllegalThreadStateException() else 0
        override fun isAlive() = active
        override fun destroy() = error("Use forced stop for this exact direct process")
        override fun destroyForcibly(): Process {
            stops++
            stopThread = Thread.currentThread()
            active = false
            return this
        }
    }
}
