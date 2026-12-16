package dev.serverlauncher.data

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.server_launcher_core.SocketRow

class ViewerListenerTest {
    @Test fun inventoryOnlyClassifiesTheSelectedTcpPort() {
        val port = 3389.toUShort()
        fun sum(vararg rows: SocketRow) = viewerListener(rows.toList(),port)
        fun row(address: String, service: UShort = port, udp: Boolean = false) =
            SocketRow(address,service,udp,"fixture")
        assertEquals(ViewerListener.None,sum(row("127.0.0.1",5900u),row("127.0.0.1",udp = true)))
        assertEquals(ViewerListener.Other,sum(row("[::]"),row("::1"),row("192.0.2.1")))
        assertEquals(ViewerListener.Loopback,sum(row("::1"),row("127.0.0.1")))
        assertEquals(ViewerListener.Wildcard,sum(row("127.0.0.1"),row("0.0.0.0")))
        assertEquals(ViewerListener.Wildcard,sum(row("::1"),row("*")))
    }
}
