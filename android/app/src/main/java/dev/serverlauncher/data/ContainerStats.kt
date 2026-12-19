package dev.serverlauncher.data

import uniffi.server_launcher_core.PanelRow

private val byteAmount = Regex("[0-9]+(?:\\.[0-9]+)? ?(?:[kKMGTPEZY]i?)?B")

private val decimalPercent = Regex("[0-9]+(?:\\.[0-9]+)?%")
private val zeroBytes = Regex("0+(?:\\.0+)? ?(?:[kKMGTPEZY]i?)?B")

internal fun reportedContainerPercent(text: String?): String? = text?.trim()?.takeIf {
    it.length <= 32 && it.matches(decimalPercent) && it.dropLast(1).toFloatOrNull()?.isFinite() == true
}

/** Only the current exact-container inspect can trigger the overview's one stats read. */
internal fun hasRunningContainerDetail(rows: List<PanelRow>?): Boolean =
    rows?.singleOrNull { it.id == "Status" }?.subtitle == "running"

internal data class ContainerOverviewUsage(val cpu: String?, val memory: DirectionalBytes?) {
    companion object {
        fun from(rows: List<PanelRow>) = ContainerOverviewUsage(
            cpu = reportedContainerPercent(rows.singleOrNull { it.id == "CPUPerc" }?.subtitle),
            memory = reportedBytesPair(rows.singleOrNull { it.id == "MemUsage" }?.subtitle)
                ?.takeUnless { it.second.matches(zeroBytes) },
        )
    }
}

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
