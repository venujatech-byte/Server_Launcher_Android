package dev.serverlauncher.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

internal const val MAX_SCRIPT_BYTES = 32 * 1024

/** A manually cleared folder is still an edit. A PRoot guest does not share Termux home. */
internal fun consoleDirectory(local: Boolean, guest: String?, preferred: String?, edits: Map<String, String>) =
    edits[guest.orEmpty()] ?: if (local && guest == null) preferred.orEmpty() else ""

@Serializable
internal enum class Interpreter { Shell, Python }

@Serializable
internal data class Snippet(
    val id: String,
    val name: String = "",
    val group: String = "",
    val directory: String = "",
    val source: String = "",
    val interpreter: Interpreter = Interpreter.Shell,
    val favorite: Boolean = false
) {
    fun valid(script: Boolean, saving: Boolean): Boolean {
        if (saving && (name.isBlank() || id.length !in 1..64 || !id.all { it.isLetterOrDigit() || it == '-' })) return false
        if (!script && (interpreter != Interpreter.Shell || '\n' in source)) return false
        if (name.length > 100 || group.length > 100 || directory.length > 4096) return false
        if (directory.startsWith('-') || directory.startsWith('~') || ".." in directory.split('/')) return false
        return source.length <= MAX_SCRIPT_BYTES && source.isNotBlank() && '\r' !in source &&
            source.reviewedUtf8Size(multiline = true) in 1..MAX_SCRIPT_BYTES &&
            name.reviewedUtf8Size() >= 0 && group.reviewedUtf8Size() >= 0 && directory.reviewedUtf8Size() >= 0
    }

    fun matches(term: String): Boolean {
        val query = term.trim()
        return query.isEmpty() || name.contains(query, true) || group.contains(query, true) ||
            directory.contains(query, true) || source.contains(query, true)
    }

    companion object {
        fun blank() = Snippet(UUID.randomUUID().toString())
        fun imported(text: String): Snippet {
            val body = text.replace("\r\n", "\n")
            val first = body.substringBefore('\n')
            val python = first.startsWith("#!") && first.substringAfterLast('/').contains("python")
            return blank().copy(source = body, interpreter = if (python) Interpreter.Python else Interpreter.Shell)
        }
    }
}

internal data class SnippetBook(val original: String?, val entries: List<Snippet>) {
    fun replacement(entry: Snippet, script: Boolean, delete: Boolean): String? {
        require(delete || entry.valid(script, saving = true))
        val index = entries.indexOfFirst { it.id == entry.id }
        val result = entries.toMutableList()
        when {
            delete -> { require(index >= 0); result.removeAt(index) }
            index >= 0 -> result[index] = entry
            else -> result.add(entry)
        }
        require(result.size <= 128)
        if (result.isEmpty()) return null
        return Json.encodeToString(result).also { require(it.toByteArray().size <= 256 * 1024) }
    }

    companion object {
        fun decode(text: String?, script: Boolean): SnippetBook {
            if (text == null) return SnippetBook(null, emptyList())
            require(text.toByteArray().size <= 256 * 1024)
            val items = Json.decodeFromString<List<Snippet>>(text)
            require(items.size <= 128 && items.distinctBy { it.id }.size == items.size)
            require(items.all { it.valid(script, saving = true) })
            return SnippetBook(text, items)
        }
    }
}
