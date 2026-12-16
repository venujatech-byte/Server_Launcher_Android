package dev.serverlauncher.data

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred

internal const val TERMUX_HOME = "/data/data/com.termux/files/home"
internal const val TERMUX_BIN = "/data/data/com.termux/files/usr/bin/"
private val binary = Regex("[a-zA-Z0-9_][a-zA-Z0-9_.+-]{0,127}")
// PRoot-Distro names are ASCII; one directory component is at most 255 bytes.
private val profile = Regex("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,254}")
// Launch also needs room for PRoot-Distro's <name>.lock on the same filesystem.
internal const val MAX_GUEST_ALIAS = 250
private const val MAX_BYTES = 96 * 1024

// PRoot may fall back to / on a bad --work-dir. Never insert data into the guard.
internal fun guestCommand(directory: String, program: String) =
    listOf("--", "/bin/sh", "-c", "cd -P \"\$0\" && exec \"\$@\"", directory, program)

// Project review can be copied into a POSIX terminal. Keep every argument intact.
internal fun reviewedLine(path: String, arguments: List<String>) =
    (listOf(path) + arguments).joinToString(" ") { part ->
        if (part.isNotEmpty() && part.all { it.isLetterOrDigit() || it in "._/-:" }) part
        else "'" + part.replace("'", "'\\''") + "'"
    }

/** A snapshot: mutating a caller's list after review cannot change the outgoing argv. */
class TermuxRequest(
    val executable: String,
    arguments: List<String> = emptyList(),
    val stdin: String? = null,
    val distro: String? = null,
    val workingDirectory: String? = null,
    val interactive: Boolean = false,
) {
    private val dispatched = AtomicBoolean()
    internal fun claim() = validationError == null && dispatched.compareAndSet(false, true)

    val arguments: List<String> = Collections.unmodifiableList(arguments.toList())
    private val program = if (distro == null) executable.removePrefix(TERMUX_BIN) else executable
    private val home = if (distro == null) TERMUX_HOME else "/root"
    private val cwd = when {
        workingDirectory.isNullOrEmpty() -> home
        workingDirectory.startsWith("/") -> workingDirectory
        else -> "$home/$workingDirectory"
    }
    internal val path = TERMUX_BIN + (if (distro == null) program else "proot-distro")
    internal val workdir = if (distro == null) cwd else TERMUX_HOME
    internal val argv = if (distro == null) this.arguments else buildList {
        addAll(listOf("login", distro, "--user", "root"))
        if (workingDirectory.isNullOrEmpty()) addAll(listOf("--", program))
        else addAll(guestCommand(cwd, program))
        addAll(this@TermuxRequest.arguments)
    }

    // Kotlin requests supply distro; Rust CommandSpec supplies an explicit login argv.
    internal val guestAlias = distro ?: if (program == "proot-distro" && argv.firstOrNull() == "login")
        argv.getOrNull(1).orEmpty() else null

    val validationError: String? = when {
        !binary.matches(program) -> "Use a program name, not a path or shell command."
        guestAlias != null && !profile.matches(guestAlias) -> "Choose an installed PRoot profile."
        guestAlias != null && guestAlias.length > MAX_GUEST_ALIAS ->
            "Choose a guest with at most $MAX_GUEST_ALIAS characters."
        !validDirectory(cwd, home) -> "Choose a working directory inside $home."
        interactive && stdin != null -> "Use a noninteractive command to send standard input."
        stdin != null && stdin.isEmpty() -> "Standard input must not be empty."
        argv.size > 256 -> "Use at most 256 arguments including the PRoot options."
        else -> inputError(argv + listOf(workdir, path, stdin.orEmpty()))
    }

    /** Only for the review surface. No shell ever parses this display text. */
    val review: String get() = validationError ?: buildString {
        appendLine(if (interactive) "Interactive session · Check prompts and results in Termux" else "Termux command")
        appendLine("Directory: " + quote(workdir))
        if (distro != null) {
            val folder = if (workingDirectory.isNullOrEmpty()) "Guest home" else quote(cwd) + " · requires /bin/sh"
            appendLine("Guest folder: $folder")
        }
        appendLine("Program: " + quote(path))
        argv.forEachIndexed { i, value -> appendLine("Argument " + (i + 1) + ": " + quote(value)) }
        if (stdin != null) append("Standard input:\n").append(stdin)
    }
}

private fun inputError(parts: List<String>): String? {
    var budget = MAX_BYTES
    for (part in parts) {
        val size = if (part.length > budget) MAX_BYTES + 1 else part.reviewedUtf8Size(multiline = true)
        if (size < 0) return "Remove invalid characters or hidden direction controls from the command."
        budget -= size + 1
        if (budget < 0) return "The command and input must fit in 96 KiB."
    }
    return null
}

private fun validDirectory(path: String, home: String) = path == home || (
    path.startsWith("$home/") && path.length <= 4096 && path.reviewedUtf8Size() >= 0 &&
        path.substring(home.length + 1).split('/').none { it.isEmpty() || it == "." || it == ".." }
)

private fun quote(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"")
    .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\""

class TermuxResult internal constructor(
    val stdout: String = "",
    val stderr: String = "",
    val exitCode: Int? = null,
    val truncated: Boolean = false,
    val message: String? = null,
    internal val policyDenied: Boolean = false,
    internal val fileMissing: Boolean = false,
) {
    val successful get() = message == null && exitCode == 0
}

internal fun invalidResult() = TermuxResult(message = "Termux returned an incomplete result. Check its version and retry.")

/** Termux sends err = Activity.RESULT_OK (-1), not the process exit code. */
internal fun decodeTermuxResult(
    err: Int?, exitCode: Int?, stdout: String?, stderr: String?,
    stdoutLength: String?, stderrLength: String?, internalError: String? = null,
): TermuxResult {
    if (err == null) return invalidResult()
    val beforeRun = exitCode == null && stdout == "" && stderr == "" &&
        stdoutLength == "0" && stderrLength == "0"
    // Never render or retain a plugin stack trace, its paths or the command itself.
    if (err != -1 && internalError?.contains("allow-external-apps", ignoreCase = true) == true) {
        // RunCommandService v0.118.3: ERRNO_FAILED before execution, not a process result.
        // A generic error mentioning the setting may suggest a check but must not revoke access.
        val denied = err == 2 && beforeRun && internalError.lineSequence().any {
            it.contains("RunCommandService") && it.contains("`allow-external-apps`") &&
                it.contains("`true`") && it.contains("`~/.termux/termux.properties`")
        }
        return TermuxResult(message = "Termux blocked external commands. Check allow-external-apps=true and run termux-reload-settings in Termux.",
            policyDenied = denied)
    }
    // Termux v0.118.3 FileUtilsErrno.ERRNO_FILE_NOT_FOUND_AT_PATH, not a process exit.
    if (err != -1) return TermuxResult(message = "Termux error $err. Check external app access, packages and directory.",
        fileMissing = err == 150 && beforeRun)
    if (exitCode == null || stdout == null) return invalidResult()
    val out = stdout.takeLast(MAX_BYTES)
    val error = stderr.orEmpty().takeLast(MAX_BYTES)
    val outSize = stdoutLength?.toLongOrNull() ?: return invalidResult()
    val errSize = stderrLength?.toLongOrNull() ?: return invalidResult()
    if (outSize < stdout.length || errSize < stderr.orEmpty().length) return invalidResult()
    return TermuxResult(out, error, exitCode, outSize > out.length || errSize > error.length)
}

internal fun TermuxResult.verifiesLink() = successful && !truncated && stderr.isEmpty() &&
    stdout.removeSuffix("\n").removeSuffix("\r") == "launcher-ok"

/** A clipped result must never turn a partial container name into a selectable profile. */
internal fun TermuxResult.installedProfiles(): List<String>? {
    if (!successful || truncated) return null
    val names = stdout.lineSequence().filter { it.isNotEmpty() }.take(257).toList()
    if (names.size > 256 || names.any { !profile.matches(it) }) return null
    return names.distinct().sorted()
}

/** The receiver only completes an already-pending result. No command is queued here. */
internal object TermuxCallbacks {
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<TermuxResult>>()
    fun register(id: String) = CompletableDeferred<TermuxResult>().also {
        check(waiting.putIfAbsent(id, it) == null)
    }

    fun deliver(id: String, decode: () -> TermuxResult) {
        val request = waiting.remove(id) ?: return
        request.complete(try { decode() } catch (_: RuntimeException) { invalidResult() })
    }

    fun withdraw(id: String) {
        waiting.remove(id)?.cancel()
    }
}
