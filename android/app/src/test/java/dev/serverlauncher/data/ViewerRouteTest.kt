package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class ViewerRouteTest {
    @Test fun privateVncEditorKeepsDisplayAndPortInTheSameBoundedLoopbackRange() {
        for (display in 0..99) {
            assertEquals(5900 + display,vncEditorPort(display.toString()))
            assertEquals(5900 + display,vncEditorPort((5900 + display).toString()))
        }
        for (value in listOf("", "-1", "100", "05900", " 5901", "5901 ", "５９０１", ":1", "6000", "5899", "443"))
            assertNull(vncEditorPort(value))
    }

    @Test fun onlyEndpointAndApprovedOptionsReachTheViewer() {
        val rdp = ViewerRoute.from(ViewerProtocol.RDP, "host.test", "3389")!!
        assertEquals("rdp://full%20address=s:host.test:3389&authentication%20level=i:1&audiomode=i:2", rdp.uri)
        val vnc = ViewerRoute.from(ViewerProtocol.VNC, "2001:db8::4", "05901")!!
        assertEquals("vnc://[2001:db8::4]:5901", vnc.uri)
        assertEquals("[::1]:65535", ViewerRoute.from(ViewerProtocol.RDP, "::1", "65535")?.endpoint)
    }

    @Test fun rejectsCredentialsAndAdditionalViewerProperties() {
        for (protocol in ViewerProtocol.entries) {
            listOf("user:pass@host", "host&username=s:a", "host%26a", "host#x", "host?x",
                "evil\\host", "host:1", "host\r\npassword=s:abc").forEach {
                assertNull(ViewerRoute.from(protocol, it, "1"))
            }
            listOf("", "0", "-1", "65536", " 1", "1&a", "1.1", "１", "1\n").forEach {
                assertNull(ViewerRoute.from(protocol, "server", it))
            }
        }
    }
}
