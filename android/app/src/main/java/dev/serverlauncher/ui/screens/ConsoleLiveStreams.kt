package dev.serverlauncher.ui.screens

internal enum class ConsoleLiveStream { All, Output, Errors }
internal enum class ConsoleLiveEmpty { Waiting, NoStdout, NoStderr }

internal data class ConsoleLiveStreams(
    val stdout: String, val stderr: String, val empty: ConsoleLiveEmpty?,
)

/** Client-side selection only. Streams are never combined, relabelled, or written back. */
internal fun selectConsoleLiveStreams(stdout: String, stderr: String, choice: ConsoleLiveStream): ConsoleLiveStreams {
    val shownOutput = if (choice == ConsoleLiveStream.Errors) "" else stdout
    val shownError = if (choice == ConsoleLiveStream.Output) "" else stderr
    val empty = when {
        shownOutput.isNotEmpty() || shownError.isNotEmpty() -> null
        stdout.isEmpty() && stderr.isEmpty() -> ConsoleLiveEmpty.Waiting
        choice == ConsoleLiveStream.Output -> ConsoleLiveEmpty.NoStdout
        else -> ConsoleLiveEmpty.NoStderr
    }
    return ConsoleLiveStreams(shownOutput,shownError,empty)
}
