package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class DesktopChecksTest {
    @Test fun sshReviewShowsTheRealAccountAndDoesNotInterpretFormatControls() {
        assertEquals("[2001:db8::2]:2222 · deploy",accountEndpoint("2001:db8::2",2222,"deploy"))
        assertEquals("host.test:22 · devU+202eops",accountEndpoint("host.test",22,"dev\u202eops"))
    }

    @Test fun onlyExactDesktopUnitsMatchTheRequestedProtocol() {
        assertTrue(desktopUnit("xrdp-sesman.service",ViewerProtocol.RDP))
        assertFalse(desktopUnit("xrdp-sesman.service",ViewerProtocol.VNC))
        for (name in listOf("vncserver@:1.service","tigervncserver@3.service","wayvnc.service")) {
            assertTrue(desktopUnit(name,ViewerProtocol.VNC))
            assertFalse(desktopUnit(name,ViewerProtocol.RDP))
        }
        for (protocol in ViewerProtocol.entries) {
            assertTrue(desktopUnit("gnome-remote-desktop.service",protocol))
            for (name in listOf("ssh.service","xrdp.service.old","vncserver@user.service",
                "tigervncserver@:1.service\n","fake-vncserver.service","browser.socket"))
                assertFalse(desktopUnit(name,protocol))
        }
    }

    @Test fun explicitPhoneAddressesAreNotMistakenForRemoteTunnels() {
        for (host in listOf("localhost","app.LOCALHOST.","0.0.0.0","127.0.0.1","127.12.13.14","::",
            "::1","0000:0:0:0:0:0:0:01","::ffff:7f00:0001","::7f03:1","::FFFF:0:0"))
            assertTrue(host,phoneLocalAddress(host))
        for (host in listOf("host.test","127.example.org","192.0.2.2","localhost.example.org","2001:db8::1",
            "1::","::ffff:c000:201","2001:42::7f00:1","::2"))
            assertFalse(host,phoneLocalAddress(host))
    }
}
