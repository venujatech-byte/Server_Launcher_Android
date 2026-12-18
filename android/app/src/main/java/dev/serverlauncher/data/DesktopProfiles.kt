package dev.serverlauncher.data

import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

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

/** Non-secret viewer defaults; the exact verified SSH owner is represented by a bounded digest. */
@Serializable
internal data class HostViewerSettings(
    val protocol: ViewerProtocol,
    val binding: String,
    val port: Int,
    val xrdpTls: Boolean = false,
    val rdpSize: RdpSize = RdpSize.Standard,
    val useSshAccount: Boolean = false,
    private val fixedRdp: JsonElement? = null,
) {
    init {
        require(binding.length == 64 && binding.all { it in '0'..'9' || it in 'a'..'f' })
        when (protocol) {
            ViewerProtocol.RDP -> require(port == 3389)
            ViewerProtocol.VNC -> require(port in 5900..5999 && !xrdpTls && rdpSize == RdpSize.Standard &&
                !useSshAccount)
        }
    }

    val customRdpSize: RdpCustomSize? get() {
        if (protocol != ViewerProtocol.RDP) return null
        val pair = fixedRdp as? JsonArray ?: return null
        if (pair.size != 2) return null
        fun pixels(index: Int) = (pair[index] as? JsonPrimitive)?.takeUnless { it.isString }?.content
        return RdpCustomSize.parse(pixels(0) ?: return null,pixels(1) ?: return null)
    }

    fun withCustomRdpSize(size: RdpCustomSize?) = copy(fixedRdp = size
        ?.takeIf { protocol == ViewerProtocol.RDP }
        ?.let { JsonArray(listOf(JsonPrimitive(it.width.toInt()),JsonPrimitive(it.height.toInt()))) })

    // Bad optional dimensions must not make an otherwise valid notebook unavailable.
    fun withoutInvalidCustomSize() =
        if (fixedRdp == null || customRdpSize != null) this else copy(fixedRdp = null)
}

internal fun viewerHostBinding(id: String, address: String, sshPort: Int, user: String, pin: String?,
                               strict: Boolean): String? {
    if (!hasVerifiedRoute(strict,address,pin) || id.length !in 1..128 || sshPort !in 1..65535 ||
        user.length !in 1..128 || user.any { it.isWhitespace() || it.isISOControl() }) return null
    val preimage = listOf(id,address,sshPort.toString(),user,pin.orEmpty()).joinToString("") { "${it.length}:$it" }
    val hex = "0123456789abcdef"
    return buildString {
        for (byte in MessageDigest.getInstance("SHA-256").digest(preimage.encodeToByteArray())) {
            val n = byte.toInt() and 255
            append(hex[n shr 4]).append(hex[n and 15])
        }
    }
}

@Serializable
internal data class DesktopProfiles(
    val schema: Int, val items: List<DesktopProfile>, val viewerSettings: List<HostViewerSettings> = emptyList(),
) {
    init {
        require(schema == 1 && items.size <= 32)
        require(items.map { it.nickname.lowercase() }.distinct().size == items.size)
        require(viewerSettings.size <= ViewerProtocol.entries.size &&
            viewerSettings.map { it.protocol }.distinct().size == viewerSettings.size)
    }

    fun settings(protocol: ViewerProtocol, binding: String?) =
        viewerSettings.firstOrNull { it.protocol == protocol && it.binding == binding }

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
        return Snapshot(workspace, source, profiles.copy(
            viewerSettings = profiles.viewerSettings.map(HostViewerSettings::withoutInvalidCustomSize)))
    }

    fun commit(old: Snapshot, previous: DesktopProfile?, updated: DesktopProfile?): Snapshot =
        commit(old,old.profiles.edit(previous,updated))

    fun saveSettings(old: Snapshot, settings: HostViewerSettings): Snapshot = commit(old,
        old.profiles.copy(viewerSettings = old.profiles.viewerSettings.filterNot {
            it.protocol == settings.protocol
        } + settings.withoutInvalidCustomSize()))

    private fun commit(old: Snapshot, profiles: DesktopProfiles): Snapshot {
        require(workspace == old.workspace)
        val value = if (profiles.items.isEmpty() && profiles.viewerSettings.isEmpty()) null else Json.encodeToString(profiles)
        // Existing encrypted notebook checks both active workspace and exact expected bytes.
        write(workspace, "desktop", old.source, value)
        return load().also { check(it.source == value) }
    }
}
