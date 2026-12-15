package dev.serverlauncher.data

/** Document IDs are opaque provider handles, not filesystem paths. Never split or concatenate them. */
internal data class PhoneItem(val id: String, val label: String, val directory: Boolean, val size: ULong? = null)
internal class PhoneTrail private constructor(private val folders: List<PhoneItem>) {
    val current get() = folders.last()
    val parent get() = if (folders.size > 1) PhoneTrail(folders.dropLast(1)) else null
    fun accepts(id: String) = id.length in 1..4096 && '\u0000' !in id && folders.none { it.id == id }
    fun enter(item: PhoneItem): PhoneTrail? =
        if (item.directory && validFileName(item.label) && accepts(item.id) && folders.size < 64)
            PhoneTrail(folders + item) else null

    companion object {
        fun root(id: String): PhoneTrail {
            require(id.length in 1..4096 && '\u0000' !in id)
            return PhoneTrail(listOf(PhoneItem(id, "", true)))
        }
    }
}

internal class PhoneListing(private val trail: PhoneTrail) {
    private val rows = linkedMapOf<String, PhoneItem>()
    private var visited = 0
    var partial = false
        private set
    fun append(id: String?, name: String?, directory: Boolean, virtual: Boolean, size: Long?): Boolean {
        if (++visited > 512) { partial = true; return false }
        if (id == null || !trail.accepts(id) || name == null || !validFileName(name) || virtual || id in rows) {
            partial = true
        } else {
            rows[id] = PhoneItem(id, name, directory, size?.takeIf { it >= 0 }?.toULong())
        }
        return true
    }
    fun items() = rows.values.sortedWith(compareBy({ !it.directory }, { it.label }))
}
