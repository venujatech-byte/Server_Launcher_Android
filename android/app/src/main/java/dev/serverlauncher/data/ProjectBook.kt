package dev.serverlauncher.data

import java.net.URI
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// A user-authored documentation link, not a callback, SSH tunnel or an authenticated URL.
internal fun projectLinkAllowed(url: String): Boolean {
    if (url.length > 512 || !url.startsWith("https://") || url.any { it.code !in 33..126 }) return false
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    val host = uri.host ?: return false
    val port = if (uri.port == -1) "" else if (uri.port in 1..65535) ":${uri.port}" else return false
    val labels = host.split('.')
    if (host.length > 253 || labels.size < 2 || labels.last().length < 2 ||
        !labels.last().all(Char::isLetter) || labels.last().equals("localhost", true) ||
        labels.any { it.length !in 1..63 || it.startsWith("xn--", true) }) return false
    val path = uri.rawPath.orEmpty()
    return url == "https://$host$port$path" && "//" !in path &&
        path.all { it.isLetterOrDigit() || it in "/._~-" } && path.split('/').none { it == "." || it == ".." }
}

@Serializable
internal data class ProjectLink(val label: String, val url: String) {
    init { require(projectNameValid(label) && projectLinkAllowed(url)) }
}

@Serializable
internal data class StartPolicy(val restartOnFailure: Boolean, val delay: Int, val stopTimeout: Int) {
    init { require(delay in 1..60 && stopTimeout in 1..120) }
}

@Serializable
internal data class ProjectOptions(
    val links: List<ProjectLink> = emptyList(),
    val policy: StartPolicy? = null,
    val observePort: Boolean = false,
    val group: String = ""
) {
    init {
        require(links.size <= 8 && links.distinctBy { it.url }.size == links.size)
        require(group.isEmpty() || (group == group.trim() && projectNameValid(group)))
    }
}

/** At most four extra snapshots after the normal read. No retry loop can outlive the screen. */
internal class ListenerWindow(private val port: Int, private val started: Long) {
    private var remaining = 4

    fun retry(open: Set<Int>, now: Long): Boolean {
        if (port in open || now - started !in 0L..8_000L) remaining = 0
        if (remaining == 0) return false
        remaining--
        return true
    }
}

// Stable project identifiers survive port changes. Rust independently checks that every ID
// still belongs to this workspace during the compare-and-set and drops deleted projects.
internal class ProjectBook private constructor(val original: String?, val entries: Map<String, ProjectOptions>) {
    /** For display only. The same local port may be reused by a different project later. */
    fun groups(ids: Map<UShort, String>): Map<UShort, String> = buildMap {
        for ((port, id) in ids) {
            val name = this@ProjectBook.entries[id]?.group
            if (!name.isNullOrEmpty()) put(port, name)
        }
    }

    fun replacement(id: String, next: ProjectOptions): String? {
        require(projectUnit(id) != null)
        val changed = if (next == ProjectOptions()) entries - id else entries + (id to next)
        require(changed.size <= 64)
        if (changed.isEmpty()) return null
        return Json.encodeToString(changed).also { require(it.toByteArray().size <= 256 * 1024) }
    }

    companion object {
        fun decode(text: String?): ProjectBook {
            if (text == null) return ProjectBook(null, emptyMap())
            require(text.toByteArray().size <= 256 * 1024)
            val values = Json.decodeFromString<Map<String, ProjectOptions>>(text)
            require(values.size <= 64 && values.keys.all { projectUnit(it) != null })
            return ProjectBook(text, values)
        }
    }
}
