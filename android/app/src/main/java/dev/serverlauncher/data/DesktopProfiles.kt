package dev.serverlauncher.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** No free-form URI attributes, saved sign-in data, or implicit trust in an external app. */
@Serializable
internal data class DesktopProfile(
    val nickname: String,
    val protocol: ViewerProtocol,
    val address: String,
    val port: Int,
    val copyOnly: Boolean = false,
    val audio: Int = 2,
    val lowBandwidth: Boolean = false,
) {
    init {
        require(nickname.length in 1..48 && nickname.trim() == nickname && validFileName(nickname))
        require(ViewerRoute.from(protocol, address, port.toString(), audio, lowBandwidth) != null)
    }
}

@Serializable
internal data class DesktopProfiles(val schema: Int, val items: List<DesktopProfile>) {
    init {
        require(schema == 1 && items.size <= 32)
        require(items.map { it.nickname.lowercase() }.distinct().size == items.size)
    }

    fun edit(previous: DesktopProfile?, updated: DesktopProfile?): DesktopProfiles {
        val next = items.toMutableList()
        if (previous == null) next.add(requireNotNull(updated))
        else {
            val index = next.indexOf(previous)
            require(index >= 0)
            if (updated == null) next.removeAt(index) else next[index] = updated
        }
        return copy(items = next)
    }
}

internal class DesktopBook(
    private val workspace: String,
    private val read: (String,String) -> String?,
    private val write: (String,String,String?,String?) -> Unit,
) {
    data class Snapshot(val workspace: String, val source: String?, val profiles: DesktopProfiles)

    fun load(): Snapshot {
        val source = read(workspace, "desktop")
        val profiles = if (source == null) DesktopProfiles(1, emptyList()) else Json.decodeFromString<DesktopProfiles>(source)
        return Snapshot(workspace, source, profiles)
    }

    fun commit(old: Snapshot, previous: DesktopProfile?, updated: DesktopProfile?): Snapshot {
        require(workspace == old.workspace)
        val profiles = old.profiles.edit(previous,updated)
        val value = if (profiles.items.isEmpty()) null else Json.encodeToString(profiles)
        // Existing encrypted notebook checks both active workspace and exact expected bytes.
        write(workspace, "desktop", old.source, value)
        return load().also { check(it.source == value) }
    }
}
