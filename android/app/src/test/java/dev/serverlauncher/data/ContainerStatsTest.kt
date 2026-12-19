package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.PanelRow

class ContainerStatsTest {
    private fun net(values: String) = PanelRow("NetIO", "", values, "", "")
    private fun block(values: String) = PanelRow("BlockIO", "", values, "", "")

    @Test fun cumulativeDirectionsAreDistinctAndUnitsArePreserved() {
        val io = ContainerIo.from(listOf(net("539kB / 606kB"), block("0B / 13.3 MB")))
        assertEquals(DirectionalBytes("539kB", "606kB"), io.network)
        assertEquals(DirectionalBytes("0B", "13.3 MB"), io.block)
        val fractional = ContainerIo.from(listOf(net("64MiB / 0B"), block("7.3GB / 3GB")))
        assertEquals(DirectionalBytes("64MiB", "0B"), fractional.network)
        assertEquals(DirectionalBytes("7.3GB", "3GB"), fractional.block)
    }

    @Test fun anIncompleteOrInvalidPairIsNotAZeroOrAPartialCounter() {
        for (bad in listOf("", "--", "-- / 0B", "1kB", "0B / --", "0 / 0", "1MB/s / 2B",
            "0B / 0B / 0B", "-1B / 2B", "1B\n / 2B", "1,2MB / 3B", "0B / NaNB", "1".repeat(90) + "B / 1MB")) {
            val io = ContainerIo.from(listOf(net(bad), block("1B / 2B")))
            assertNull(bad, io.network)
            assertEquals(DirectionalBytes("1B", "2B"), io.block)
        }
        assertEquals(ContainerIo(null, null), ContainerIo.from(emptyList()))
    }

    @Test fun aRepeatedMetricIsNotSilentlyChosen() {
        assertNull(ContainerIo.from(listOf(net("1B / 2B"), net("3B / 4B"))).network)
    }
}
