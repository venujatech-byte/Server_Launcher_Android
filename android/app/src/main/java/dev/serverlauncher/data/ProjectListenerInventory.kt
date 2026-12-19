package dev.serverlauncher.data

import uniffi.server_launcher_core.SocketRow

internal data class ProjectListenerInventory(
    val tcpPorts: Set<Int>,
    val exactLoopbackPorts: Set<Int>,
)

/** A snapshot is a hint, not proof of ownership, accessibility or future binding. */
internal fun projectListenerInventory(rows: List<SocketRow>): ProjectListenerInventory {
    val tcp = rows.filterNot(SocketRow::udp).groupBy(SocketRow::port)
    val observed = tcp.keys.mapTo(mutableSetOf()) { it.toInt() }
    val loopback = tcp.entries.mapNotNullTo(mutableSetOf()) { (port, entries) ->
        port.toInt().takeIf { viewerListener(entries, port) == ViewerListener.Loopback }
    }
    return ProjectListenerInventory(observed, loopback)
}
