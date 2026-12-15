package dev.serverlauncher.data

import uniffi.server_launcher_core.ContainerOptions

internal data class ContainerLimits(val cpu: String = "", val memory: String = "", val restart: Boolean = false) {
    val valid get() = cpu.optionalWithin(1..256) && memory.optionalWithin(64..1_048_576)
    fun options(ports: String): ContainerOptions {
        require(valid)
        return ContainerOptions(ports, cpu.ifEmpty { "0" }.toUShort(), memory.ifEmpty { "0" }.toUInt(), restart)
    }
}

private fun String.optionalWithin(bounds: IntRange) = isEmpty() ||
    (all { it in '0'..'9' } && toIntOrNull()?.let { it in bounds } == true)
