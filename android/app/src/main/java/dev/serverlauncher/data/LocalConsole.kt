package dev.serverlauncher.data

internal const val SHELL_CONSOLE = 1
internal const val SHELL_CONSOLE_ACTION = "dev.serverlauncher.action.LOCAL_CONSOLE"
internal const val SHELL_BIND_SCHEME = "dev.serverlauncher.console"
internal val consoleInstance = Regex("console_[0-9a-f]{32}")

internal enum class ConsoleTool(val line: String, val argv: List<String>?) {
    Id("id", null),
    PtyCheck("pty-check", null),
    PipeCheck("pipe-check", null),
    Directory("pwd", listOf("/system/bin/toybox", "pwd")),
    Kernel("uname", listOf("/system/bin/toybox", "uname")),
    KernelDetails("uname -a", listOf("/system/bin/toybox", "uname", "-a")),
    Uptime("uptime", listOf("/system/bin/toybox", "uptime")),
}

private fun consoleTool(line: String) = ConsoleTool.entries.firstOrNull { it.line == line }

internal fun validLocalConsoleCommand(line: String) = consoleTool(line) != null

/** One admission on the service main thread. No arbitrary command or stdin. */
internal class ShellAdmission {
    private var used = false

    fun claim(requestMode: Int, line: String): ConsoleTool? {
        if (used || requestMode != SHELL_CONSOLE) return null
        val tool = consoleTool(line) ?: return null
        used = true
        return tool
    }
}

/** Native linkage is distinct from a refused tool or a denied PTY operation. */
internal fun runLocalPtyCheck(
    isolated: () -> Boolean, loadNative: () -> Unit, inspectNative: () -> Int,
): ShellResult {
    if (!isolated()) return ShellResult(ShellState.ToolUnavailable)
    val stage = try {
        loadNative()
        if (!isolated()) return ShellResult(ShellState.ToolUnavailable)
        inspectNative()
    } catch (_: LinkageError) { return ShellResult(ShellState.PtyNativeUnavailable) }
    catch (_: SecurityException) { return ShellResult(ShellState.ToolUnavailable) }
    return ShellResult(ShellState.Finished,localPtyMessage(stage),if (stage == 7) 0 else 1)
}

/** Fixed diagnostic only: never returns a device path, descriptor or raw errno. */
internal fun localPtyMessage(stage: Int): String = when (stage) {
    0 -> "The isolated process could not open a PTY master."
    1 -> "The isolated process opened a PTY master but could not prepare its slave."
    2 -> "The isolated process could not open the PTY slave as a terminal."
    3 -> "The isolated process opened both PTY ends. Data flow was not verified."
    4 -> "The isolated process could not set up the PTY for a byte check."
    5 -> "The PTY did not pass the input byte to its slave."
    6 -> "The PTY did not return the output byte to its master."
    7 -> "The isolated process sent bytes through the PTY in both directions. No shell or package runtime was started."
    else -> "PTY capability could not be verified in the isolated process."
}
