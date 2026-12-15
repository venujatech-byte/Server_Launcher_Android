package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class RemoteEndpointTest {
    @Test fun automaticLoginNeedsEveryGuard() {
        for (mask in 0..15) {
            val allowed = mayConnectAutomatically(mask and 1 != 0, mask and 2 != 0, mask and 4 != 0, mask and 8 != 0)
            assertEquals("mask $mask", mask == 7, allowed)
        }
    }

    @Test fun acceptsSingleHostsWithoutResolvingThem() {
        listOf("host", "nas-1.local.", "Example.test", "192.0.2.1", "2001:db8::1",
            "::1", "a:b:c:d:e:f:10:11").forEach { assertTrue(it, validRemoteAddress(it)) }
        assertEquals("[2001:db8::1]:3389", endpointLabel("2001:db8::1", 3389))
        assertEquals("nas:5900", endpointLabel("nas", 5900))
    }

    @Test fun rejectsAmbiguousRoutesAndInjectedUriFields() {
        listOf("", ".host", "a..b", "a.b..", "a-.test", "x".repeat(64), "-oProxyCommand=bad",
            " 192.0.2.1", "192.0.2.01", "127.1", "256.0.0.1", "0x7f.0.0.1", "2130706433",
            "[::1]", "1::2::3", "1:2:3:4:5:6:7:8:9", ":::", "fe80::1%en0", "bad:port", "host:3389",
            "user@host", "rdp://host", "host?query", "host/#x", "host%00", "host\nother",
            "one\u202Ehost").forEach { assertFalse(it, validRemoteAddress(it)) }
    }

    @Test fun legacyUncheckedProfilesAndMissingPinsCannotAuthenticate() {
        val pin = "SHA256:" + "A".repeat(43)
        assertTrue(hasVerifiedRoute(true, "host.test", pin))
        assertFalse(hasVerifiedRoute(false, "host.test", pin))
        assertFalse(hasVerifiedRoute(true, "host.test", null))
        assertFalse(hasVerifiedRoute(true, "host.test", "SHA256:incomplete"))
        assertFalse(hasVerifiedRoute(true, "other@host.test", pin))
    }
}
