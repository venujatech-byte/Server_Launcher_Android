package dev.serverlauncher.data

import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A listener is evidence about a port, not evidence that a particular project
 * owns the process. Unknown has its own state; never count it as stopped.
 */
internal enum class PortState { Listening, Quiet, Unknown }

internal fun Set<Int>?.portState(port: Int) = when {
    this == null -> PortState.Unknown
    port in this -> PortState.Listening
    else -> PortState.Quiet
}

internal fun portMatches(port: Int, query: String, vararg fields: String): Boolean {
    val term = query.trim()
    return term.isEmpty() || port.toString().contains(term) || fields.any { it.contains(term, ignoreCase = true) }
}

@Serializable
internal data class ProjectFile(val name: String, val port: Int, val cwd: String, val command: String)

internal fun parseProjectFile(text: String): ProjectFile = Json.decodeFromString<ProjectFile>(text).also {
    require(it.port in 1..65535 && it.name.isNotBlank() && it.cwd.isNotBlank() && it.command.isNotBlank())
    // Rust validates command shape and path again before the user can save.
    require(listOf(it.name, it.cwd, it.command).none { field -> field.any(Char::isISOControl) })
}

// Providers may not report file size and an exported file can change between stat and open.
internal fun InputStream.readBoundedUtf8(limit: Int): String {
    val result = ByteArrayOutputStream()
    val bytes = ByteArray(4096)
    while (true) {
        val count = read(bytes, 0, minOf(bytes.size, limit + 1 - result.size()))
        if (count < 0) break
        require(count > 0 && count <= limit - result.size())
        result.write(bytes, 0, count)
    }
    return result.toByteArray().decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
}
