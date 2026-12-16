package dev.serverlauncher.data

/** Search metadata only. Quick never labels a row with a command, script body or private path. */
internal data class QuickHit(val id: String, val name: String, val group: String)

internal fun quickHits(book: SnippetBook?, query: String): List<QuickHit> {
    val term = query.trim()
    if (book == null || term.isEmpty() || term.length > 120) return emptyList()
    return book.entries.mapNotNull {
        if (it.name.contains(term, true) || it.group.contains(term, true)) QuickHit(it.id, it.name, it.group)
        else null
    }
}
