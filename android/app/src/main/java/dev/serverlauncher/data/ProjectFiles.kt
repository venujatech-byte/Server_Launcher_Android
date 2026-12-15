package dev.serverlauncher.data

import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.decodeStructure
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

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

internal fun projectNameValid(name: String) = name.isNotBlank() && name.length <= 100 &&
    name.none { it.isISOControl() || it.category == CharCategory.FORMAT } &&
    name.encodeToByteArray().let { it.size <= 100 && it.decodeToString() == name }

internal fun loopbackLaunch(port: String): String? {
    val number = port.takeIf { it.length in 1..5 && it.all { c -> c in '0'..'9' } }?.toIntOrNull() ?: return null
    return if (number in 1..65535) "python3 -m http.server $number --bind 127.0.0.1" else null
}

// A portable file must describe just one unambiguous draft. In particular, the default
// Int deserializer accepts quoted values and a JsonObject would silently merge duplicate keys.
private object ProjectImport : DeserializationStrategy<ProjectFile> {
    override val descriptor = ProjectFile.serializer().descriptor
    override fun deserialize(decoder: Decoder) = decoder.decodeStructure(descriptor) {
        val fields = mutableMapOf<String, String>()
        while (true) {
            val index = decodeElementIndex(descriptor)
            if (index == CompositeDecoder.DECODE_DONE) break
            val key = descriptor.getElementName(index)
            require(key !in fields)
            val item = decodeSerializableElement(descriptor, index, JsonPrimitive.serializer())
            require(item.isString == (key != "port"))
            require(item.content.isNotBlank() && item.content.none { it.isISOControl() || it.category == CharCategory.FORMAT })
            fields[key] = item.content
        }
        val name = requireNotNull(fields["name"])
        val port = requireNotNull(fields["port"]).toInt()
        require(projectNameValid(name) && port in 1..65535 && fields["port"] == port.toString())
        // The native command and project-path policy still runs before the draft can be saved.
        ProjectFile(name, port, requireNotNull(fields["cwd"]), requireNotNull(fields["command"]))
    }
}

internal fun parseProjectFile(text: String): ProjectFile = Json.decodeFromString(ProjectImport, text)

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
