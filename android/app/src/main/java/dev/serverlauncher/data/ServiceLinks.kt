package dev.serverlauncher.data

private const val MAX_LINK_DETAIL = 16_384
private const val MAX_DIRECT_LINKS = 128
private val relationship = setOf("Requires", "Wants", "RequiredBy", "WantedBy", "Before",
    "After", "Conflicts", "PartOf", "BindsTo")
private val unitLabel = Regex("[A-Za-z0-9_.:@\\\\-]{1,255}")
private val stateLabel = Regex("[a-z][a-z0-9-]{0,47}")
internal data class UnitLink(val kind: String, val name: String)
internal data class UnitLinksSnapshot(val canonical: Boolean, val links: List<UnitLink>)
private val readableUnitSuffixes = listOf(".service", ".target", ".mount", ".socket")
private val specialRootUnits = setOf("-.mount", "-.slice", "-.automount")
private fun unitName(value: String) = value in specialRootUnits ||
    unitLabel.matches(value) && !value.startsWith('-')

internal fun canReadUnitLink(parent: String, name: String): Boolean =
    name != parent && unitName(name) && readableUnitSuffixes.any { suffix ->
        name.endsWith(suffix) && name.length > suffix.length && !name.removeSuffix(suffix).endsWith('@')
    }

private fun metadata(output: String, keys: Set<String>): Map<String, String>? {
    if (output.length !in 1..MAX_LINK_DETAIL || !output.endsWith('\n') || '\r' in output) return null
    val fields = mutableMapOf<String, String>()
    for (line in output.removeSuffix("\n").lineSequence()) {
        val split = line.indexOf('=')
        if (split <= 0) return null
        val field = line.substring(0, split)
        if (field !in keys || fields.put(field, line.substring(split + 1)) != null) return null
    }
    return fields.takeIf { it.keys == keys }
}

internal fun directUnitLinks(output: String, selected: String): UnitLinksSnapshot? {
    val metadata = metadata(output, relationship + setOf("Id", "LoadState")) ?: return null
    val canonical = metadata["Id"] == selected && metadata["LoadState"] == "loaded"
    if (metadata["Id"]?.let(::unitName) != true || metadata["LoadState"]?.let(stateLabel::matches) != true)
        return null
    val links = mutableListOf<UnitLink>()
    for (kind in relationship) {
        val names = metadata[kind].orEmpty()
        if (names.isEmpty()) continue
        val seen = hashSetOf<String>()
        for (name in names.split(' ')) {
            if (!unitName(name) || !seen.add(name) || links.size == MAX_DIRECT_LINKS) return null
            links.add(UnitLink(kind, name))
        }
    }
    return UnitLinksSnapshot(canonical, links)
}
