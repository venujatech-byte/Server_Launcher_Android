package dev.serverlauncher.data

private const val MAX_LINK_DETAIL = 16_384
private const val MAX_DIRECT_LINKS = 128
private val relationship = setOf("Requires", "Wants", "RequiredBy", "WantedBy", "Before",
    "After", "Conflicts", "PartOf", "BindsTo")
private val unitLabel = Regex("[A-Za-z0-9_.:@\\\\-]{1,255}")
private val stateLabel = Regex("[a-z][a-z0-9-]{0,47}")
private val activeStates = setOf("active", "reloading", "inactive", "failed", "activating",
    "deactivating", "maintenance", "refreshing")

internal data class UnitLink(val kind: String, val name: String)
internal data class UnitLinksSnapshot(val canonical: Boolean, val links: List<UnitLink>)
internal data class LinkedServiceState(val active: String, val substate: String)

private fun unitName(value: String) = unitLabel.matches(value) && !value.startsWith('-')

internal fun canReadUnitLink(parent: String, name: String): Boolean =
    name != parent && name.length > ".service".length && name.endsWith(".service") &&
        !name.endsWith("@.service") && unitName(name)

private fun metadata(output: String, keys: Set<String>, ignoreOther: Boolean = false): Map<String, String>? {
    if (output.length !in 1..MAX_LINK_DETAIL || !output.endsWith('\n') || '\r' in output) return null
    val fields = mutableMapOf<String, String>()
    for (line in output.removeSuffix("\n").lineSequence()) {
        val split = line.indexOf('=')
        if (split <= 0) return null
        val field = line.substring(0, split)
        if (field !in keys) {
            if (ignoreOther) continue
            return null
        }
        if (fields.put(field, line.substring(split + 1)) != null) return null
    }
    return fields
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

internal fun linkedServiceState(output: String, unit: String): LinkedServiceState? {
    if (!canReadUnitLink("", unit)) return null
    val fields = metadata(output, setOf("Id", "LoadState", "ActiveState", "SubState"),
        ignoreOther = true) ?: return null
    if (fields["Id"] != unit || fields["LoadState"] != "loaded") return null
    val active = fields["ActiveState"]?.takeIf(activeStates::contains) ?: return null
    val substate = fields["SubState"]?.takeIf(stateLabel::matches) ?: return null
    return LinkedServiceState(active, substate)
}
