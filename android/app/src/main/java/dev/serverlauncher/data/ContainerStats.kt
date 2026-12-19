package dev.serverlauncher.data

import uniffi.server_launcher_core.PanelRow

private val byteAmount = Regex("[0-9]+(?:\\.[0-9]+)? ?(?:[kKMGTPEZY]i?)?B")

internal data class DirectionalBytes(val first: String, val second: String)

private fun reportedBytesPair(text: String?): DirectionalBytes? {
    if (text == null || text.length > 96) return null
    val parts = text.split('/', limit = 3)
    if (parts.size != 2) return null
    val (first, second) = parts.map { it.trim(' ') }
    if (!first.matches(byteAmount) || !second.matches(byteAmount)) return null
    return DirectionalBytes(first, second)
}

internal data class ContainerIo(val network: DirectionalBytes?, val block: DirectionalBytes?) {
    companion object {
        fun from(rows: List<PanelRow>) = ContainerIo(
            network = reportedBytesPair(rows.singleOrNull { it.id == "NetIO" }?.subtitle),
            block = reportedBytesPair(rows.singleOrNull { it.id == "BlockIO" }?.subtitle),
        )
    }
}
