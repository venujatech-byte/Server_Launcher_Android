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
        assertTrue(localPtyMessage(3).contains("No shell or package runtime was started"))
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
        var reads = 0
        var stops = 0
        var stopThread: Thread? = null

        override fun getOutputStream() = object : ByteArrayOutputStream() {
            override fun close() { stdinClosed = true }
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
