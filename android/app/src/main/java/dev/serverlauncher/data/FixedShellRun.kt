package dev.serverlauncher.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

internal const val SHELL_LIMIT = 16 * 1024
internal const val SHELL_TOOL_WAIT_MS = 6_000L

internal enum class ShellState(val replyCode: Int = 0) {
    Finished(1), ToolUnavailable(2), ToolFailed(3), ToolDeadline(4), PtyNativeUnavailable(5),
    Unavailable, BindRefused, ServiceLost, BindDeadline, ResponseDeadline, Stopped,
}

internal data class ShellResult(val state: ShellState, val text: String = "", val exitCode: Int? = null)

internal fun shellReply(code: Int, exit: Int, text: String?): ShellResult {
    val state = ShellState.entries.firstOrNull { code > 0 && it.replyCode == code } ?: ShellState.ToolFailed
    if (state != ShellState.Finished) return ShellResult(state)
    if (exit !in -1..255 || text == null || text.length > SHELL_LIMIT + 64)
        return ShellResult(ShellState.ToolFailed)
    return ShellResult(state, text, exit.takeIf { it >= 0 })
}

internal fun basicOutput(input: InputStream): String {
    val bytes = ByteArrayOutputStream()
    val part = ByteArray(2048)
    while (bytes.size() <= SHELL_LIMIT) {
        val n = input.read(part, 0, minOf(part.size, SHELL_LIMIT + 1 - bytes.size()))
        if (n < 0) break
        if (n == 0) throw IOException("Empty read")
        bytes.write(part, 0, n)
    }
    return bytes.toByteArray().decodeToString(0, minOf(bytes.size(), SHELL_LIMIT)) +
        if (bytes.size() > SHELL_LIMIT) "\n[Output limited to 16 KiB]" else ""
}

// The probe starts only this fixed stock shell program. Nothing typed by the
// user is submitted to the shell, and it needs no command, file or network.
private val pipeCheckArgv = listOf("/system/bin/sh", "-c",
    "IFS= read -r a && IFS= read -r b && case \"\$a/\$b\" in sl-input-1/sl-input-2) echo sl-pipe-ok ;; *) exit 1 ;; esac")
private const val PIPE_PROBE_INPUT = "sl-input-1\nsl-input-2\n"
private const val PIPE_PROBE_REPLY = "sl-pipe-ok\n"

/** Only the admitted ID operation reads the service's own IDs. It never starts a process. */
internal suspend fun executeLocalConsole(
    tool: ConsoleTool, start: (List<String>) -> Process,
    identity: () -> ShellResult, report: (ShellResult) -> Unit,
) {
    if (tool == ConsoleTool.Id) {
        currentCoroutineContext().ensureActive()
        val result = identity()
        currentCoroutineContext().ensureActive()
        report(result)
    } else if (tool == ConsoleTool.PipeCheck) {
        executeFixedShell(start = { start(pipeCheckArgv) }, report = report, pipeProbe = true)
    } else if (tool.argv == null) {
        report(ShellResult(ShellState.ToolUnavailable))
    } else executeFixedShell(start = { start(tool.argv) }, report = report)
}

internal fun isolatedId(expectedUid: Int, uid: Int, effectiveUid: Int, gid: Int, effectiveGid: Int): ShellResult {
    if (expectedUid <= 0 || uid != expectedUid || effectiveUid != expectedUid || gid < 0 || effectiveGid < 0)
        return ShellResult(ShellState.ToolUnavailable)
    val group = if (effectiveGid == gid) "" else " egid=$effectiveGid"
    return ShellResult(ShellState.Finished, "uid=$uid gid=$gid$group", 0)
}

/**
 * The fixed Toybox applets and shell probe do not start a command supplied by the caller. Wait for the direct process before
 * reading its small output, so a full or silent pipe cannot hold the controller past its deadline.
 * Cancellation interrupts the worker's wait; cleanup is never performed on the service main thread.
 */
internal suspend fun executeFixedShell(
    start: () -> Process, timeoutMs: Long = SHELL_TOOL_WAIT_MS, pipeProbe: Boolean = false, report: (ShellResult) -> Unit,
) = coroutineScope {
    val worker = async(Dispatchers.IO) {
        val context = currentCoroutineContext()
        runInterruptible { readFixedShell(start, pipeProbe, context::ensureActive) }
    }
    try {
        val result = withTimeoutOrNull(timeoutMs) { worker.await() } ?: run {
            worker.cancel()
            ShellResult(ShellState.ToolDeadline)
        }
        currentCoroutineContext().ensureActive()
        report(result)
    } finally {
        worker.cancel()
    }
}

private fun readFixedShell(start: () -> Process, pipeProbe: Boolean, active: () -> Unit): ShellResult {
    active()
    val process = try { start() }
    catch (_: IOException) { return ShellResult(ShellState.ToolUnavailable) }
    catch (_: SecurityException) { return ShellResult(ShellState.ToolUnavailable) }
    return try {
        // Native spawn might complete after the timeout without handling Java interruption.
        active()
        process.outputStream.use {
            if (pipeProbe) it.write(PIPE_PROBE_INPUT.encodeToByteArray())
        }
        val exit = process.waitFor()
        val output = process.inputStream.use(::basicOutput)
        if (!pipeProbe) ShellResult(ShellState.Finished,output,exit)
        else if (exit == 0 && output == PIPE_PROBE_REPLY)
            ShellResult(ShellState.Finished,"The isolated Android shell received two test inputs and returned the expected response over pipes. No interactive shell was opened.",0)
        else ShellResult(ShellState.ToolFailed)
    } catch (_: IOException) {
        ShellResult(ShellState.ToolFailed)
    } catch (_: SecurityException) {
        ShellResult(ShellState.ToolFailed)
    } finally {
        if (process.isAlive) {
            try { process.destroyForcibly() }
            catch (_: SecurityException) { /* Termination could not be confirmed. */ }
        }
    }
}
