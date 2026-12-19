package dev.serverlauncher.data

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.server_launcher_core.SocketRow

class ProjectListenerInventoryTest {
    private fun row(address: String, port: UShort = 5173u, udp: Boolean = false) =
        SocketRow(address, port, udp, "fixture")

    @Test fun tcpStatusPreservesUnrelatedListenersButOnlyExactIpv4QualifiesForPreview() {
        val rows = listOf(row("127.0.0.1"), row("127.0.0.1"), row("*", udp = true),
            row("192.0.2.33", 8080u), row("[::1]", 8081u), row("127.0.0.1", 8082u, udp = true))
        assertEquals(ProjectListenerInventory(setOf(5173, 8080, 8081), setOf(5173)), projectListenerInventory(rows))
        assertEquals(ProjectListenerInventory(emptySet(), emptySet()), projectListenerInventory(emptyList()))
    }

    @Test fun wildcardOtherAndEvenAmbiguousSamePortRowsDoNotProveAReadyExactRoute() {
        val others = listOf("0.0.0.0", "*", "[::]", "::", "::1", "127.0.0.2",
            "192.0.2.7", "[::ffff:127.0.0.1]", "127.0.0.1%lo", "127.0.0.1 ", "unknown")
        for (other in others) {
            val expected = ProjectListenerInventory(setOf(5173), emptySet())
            val loopback = row("127.0.0.1")
            val mismatched = row(other)
            assertEquals(other, expected, projectListenerInventory(listOf(mismatched)))
            assertEquals(other, expected, projectListenerInventory(listOf(loopback, mismatched)))
            assertEquals(other, expected, projectListenerInventory(listOf(mismatched, loopback)))
        }
    }
}
