package dev.serverlauncher.data

internal const val SHELL_CONSOLE = 1
internal const val SHELL_CONSOLE_ACTION = "dev.serverlauncher.action.LOCAL_CONSOLE"
internal const val SHELL_BIND_SCHEME = "dev.serverlauncher.console"
internal val consoleInstance = Regex("console_[0-9a-f]{32}")

private enum class ConsoleTool(val line: String, val argv: List<String>) {
    Id("id", listOf("/system/bin/toybox", "id")),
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

    fun claim(requestMode: Int, line: String): List<String>? {
        if (used || requestMode != SHELL_CONSOLE) return null
        val argv = consoleTool(line)?.argv ?: return null
        used = true
        return argv
    }
}
