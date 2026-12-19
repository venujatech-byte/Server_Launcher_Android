package dev.serverlauncher.data

internal enum class ReadingStyle { Title, Heading, Paragraph, ListItem, Code }
internal data class ReadingBlock(val style: ReadingStyle, val text: String) {
    override fun toString() = "ReadingBlock($style)" // Avoid logging the project response.
}

private const val MAX_BODY_BYTES = 65_536
private const val MAX_BLOCK_CHARS = 4_096
private const val MAX_BLOCKS = 64
private const val MAX_DEPTH = 24
private const val MAX_TAGS = 1_024
private const val DOCTYPE = "<!doctype html>"
private val sections = setOf("main", "article", "section", "header", "footer", "div", "ul", "ol")
private val inline = setOf("strong", "b", "em", "i", "span", "code")
private val leaves = buildMap {
    put("title", ReadingStyle.Title)
    for (n in 1..6) put("h$n", ReadingStyle.Heading)
    put("p", ReadingStyle.Paragraph)
    put("li", ReadingStyle.ListItem)
    put("pre", ReadingStyle.Code)
}
private val entities = mapOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&apos;" to "'", "&quot;" to "\"",
    "&nbsp;" to " ")
private val entity = Regex("&(?:amp|lt|gt|apos|quot|nbsp);")
private val htmlSpace = Regex("[ \\t\\n\\r]+")
private fun String.entityText() = entity.replace(this) { entities.getValue(it.value) }

/**
 * Interpret a deliberately small self-contained text dialect, not a MIME detector or an HTML engine.
 * The only result is styled text, never a URL, input object, HTML fragment or executable element.
 */
internal fun ProjectSnapshot.staticReading(): List<ReadingBlock>? {
    if (issue != null || status == null || status !in 200..299 || body.length > MAX_BODY_BYTES ||
        body.toByteArray().size > MAX_BODY_BYTES || '\u0000' in body || '\ufffd' in body) return null
    val input = body.trim()
    if (!input.startsWith(DOCTYPE, ignoreCase = true)) return null

    val stack = mutableListOf<String>()
    val blocks = mutableListOf<ReadingBlock>()
    var htmlSeen = false
    var headSeen = false
    var bodySeen = false
    var titleSeen = false
    var active: StringBuilder? = null
    var tags = 0
    var at = DOCTYPE.length
    while (at < input.length) {
        if (input[at] != '<') {
            val next = input.indexOf('<', at).let { if (it < 0) input.length else it }
            val text = input.substring(at, next)
            val buffer = active
            if (buffer == null) {
                if (text.isNotBlank()) return null
            } else {
                if (buffer.length + text.length > MAX_BLOCK_CHARS) return null
                buffer.append(text)
            }
            at = next
            continue
        }

        val end = input.indexOf('>', at + 1)
        if (end < 0 || end - at > 16 || ++tags > MAX_TAGS) return null
        val tag = input.substring(at + 1, end).lowercase()
        at = end + 1
        if (tag.startsWith('/')) {
            val name = tag.substring(1)
            if (stack.lastOrNull() != name) return null
            stack.removeAt(stack.lastIndex)
            val style = leaves[name] ?: continue
            val unwrapped = active?.toString()?.entityText() ?: return null
            val text = if (style == ReadingStyle.Code) unwrapped else htmlSpace.replace(unwrapped, " ").trim()
            active = null
            if (text.isNotBlank()) {
                if (blocks.size >= MAX_BLOCKS) return null
                blocks.add(ReadingBlock(style, text))
            }
            continue
        }

        val parent = stack.lastOrNull()
        val layout = parent == "body" || parent in sections
        val list = parent == "ul" || parent == "ol"
        val style = leaves[tag]
        if (tag == "br" || tag == "br/" || tag == "br /") {
            val buffer = active ?: return null
            if ("title" in stack || buffer.length == MAX_BLOCK_CHARS) return null
            buffer.append(' ')
            continue
        }
        when (tag) {
            "html" -> if (parent != null || htmlSeen) return null else htmlSeen = true
            "head" -> if (parent != "html" || bodySeen || headSeen) return null else headSeen = true
            "body" -> if (parent != "html" || bodySeen) return null else bodySeen = true
            "title" -> {
                if (parent != "head" || titleSeen) return null
                titleSeen = true
                active = StringBuilder()
            }
            in sections -> if (!layout || list || active != null) return null
            in inline -> if (active == null || "title" in stack) return null
            in leaves -> {
                if (!layout || active != null || (style == ReadingStyle.ListItem) != list) return null
                active = StringBuilder()
            }
            else -> return null // No attributes, markup processing instructions or other elements.
        }
        if (stack.size >= MAX_DEPTH) return null
        stack.add(tag)
    }
    return blocks.takeIf { stack.isEmpty() && htmlSeen && bodySeen && it.any { block -> block.style != ReadingStyle.Title } }
}
