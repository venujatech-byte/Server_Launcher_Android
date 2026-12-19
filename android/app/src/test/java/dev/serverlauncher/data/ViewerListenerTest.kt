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
        assertEquals(ViewerListener.Loopback,sum(row("127.0.0.1"),row("[::]",udp = true),row("0.0.0.0",5900u)))
        for (wildcard in listOf("0.0.0.0","*","::","[::]","0:0:0:0:0:0:0:0","[0:0:0:0:0:0:0:0]")) {
            assertEquals(wildcard,ViewerListener.Wildcard,sum(row(wildcard),row("127.0.0.1"),row("192.0.2.1")))
            assertEquals(wildcard,ViewerListener.Wildcard,sum(row("192.0.2.1"),row("127.0.0.1"),row(wildcard)))
        }
        for (other in listOf("::1","[::1]","192.0.2.1","[2001:db8::1]","unrecognized","127.0.0.1 ")) {
            assertEquals(other,ViewerListener.Other,sum(row(other)))
            assertEquals(other,ViewerListener.Other,sum(row(other),row("127.0.0.1")))
            assertEquals(other,ViewerListener.Other,sum(row("127.0.0.1"),row(other)))
        }
    }
}
