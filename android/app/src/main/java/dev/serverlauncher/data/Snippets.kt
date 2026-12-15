package dev.serverlauncher.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

internal const val MAX_SCRIPT_BYTES = 32 * 1024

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
        return source.isNotBlank() && source.length <= MAX_SCRIPT_BYTES && source.toByteArray().size <= MAX_SCRIPT_BYTES &&
            listOf(name, group, directory).none { text -> text.any { it.isISOControl() || it.hidden() } } &&
            source.none { it.hidden() || it.isISOControl() && it != '\n' && it != '\t' } &&
            source.toByteArray().decodeToString() == source
    }

    fun matches(term: String): Boolean =
        listOf(name, group, directory, source).any { it.contains(term.trim(), ignoreCase = true) }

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

private fun Char.hidden() = category == CharCategory.FORMAT || this == '\u2028' || this == '\u2029'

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
