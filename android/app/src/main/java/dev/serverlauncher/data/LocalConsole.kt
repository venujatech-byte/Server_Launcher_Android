package dev.serverlauncher.data

internal const val SHELL_LEGACY = 0
internal const val SHELL_CONSOLE = 1
internal const val SHELL_CONSOLE_ACTION = "dev.serverlauncher.action.LOCAL_CONSOLE"

private enum class ConsoleTool(val line: String, val argv: List<String>) {
    Id("id", listOf("/system/bin/toybox", "id")),
    Directory("pwd", listOf("/system/bin/toybox", "pwd")),
    Kernel("uname", listOf("/system/bin/toybox", "uname")),
    KernelDetails("uname -a", listOf("/system/bin/toybox", "uname", "-a")),
    Uptime("uptime", listOf("/system/bin/toybox", "uptime")),
}

private fun consoleTool(line: String) = ConsoleTool.entries.firstOrNull { it.line == line }

internal fun validLocalConsoleCommand(line: String) = consoleTool(line) != null

internal data class ShellInvocation(val argv: List<String>, val input: String?)

/** One admission on the service main thread. The binder and request must agree. */
internal class ShellAdmission(private val mode: Int) {
    private var used = false

    fun claim(requestMode: Int, line: String): ShellInvocation? {
        if (used || mode != requestMode) return null
        val invocation = when (mode) {
            SHELL_LEGACY -> line.takeIf(::validShellLine)?.let {
                ShellInvocation(listOf("/system/bin/sh", "-s"), it)
            }
            SHELL_CONSOLE -> consoleTool(line)?.let { ShellInvocation(it.argv, null) }
            else -> null
        } ?: return null
        used = true
        return invocation
    }
}
