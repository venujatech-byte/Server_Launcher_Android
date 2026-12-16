package dev.serverlauncher.data

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class TailscaleTicketTest {
    private val token = "0123456789ab"

    @Test fun fixedHttpsDestinationWithOnlyOneBoundedSegment() {
        for (valid in listOf(token, "1".repeat(10), "f".repeat(64))) {
            val check = TailscaleTicket { 1 }
            assertTrue(check.offer(valid))
            val link = URI.create(checkNotNull(check.takeLogin()))
            assertEquals("https",link.scheme)
            assertEquals("login.tailscale.com",link.rawAuthority)
            assertEquals("/a/" + valid,link.rawPath)
            assertEquals(-1,link.port)
            assertNull(link.userInfo)
            assertNull(link.query)
            assertNull(link.fragment)
            assertNull(check.takeLogin())
            assertFalse(check.offer(token))
        }
    }

    @Test fun rejectsUrlsDelimitersControlCharactersAndOtherHandlers() {
        for (bad in listOf("", "f".repeat(9), "f".repeat(65), "authorize", "é" + token,
            "https://login.tailscale.com/a/" + token, "https://login.tailscale.com.evil.test/a/" + token,
            "intent://" + token, "evil@" + token, token + ".evil.test", token + "?next=1",
            token + "/more", token + "#fragment", token + "%2f", token + "\\", " " + token,
            token + "\n", token + "\u0000", token + "\u202e", token + "１")) {
            val check = TailscaleTicket { 9 }
            assertFalse(check.offer(bad))
            assertNull(check.takeLogin())
            assertFalse(check.permitStop(false))
        }
    }

    @Test fun onlyAnExplicitLaunchCanParkOneUnlockedStop() {
        val check = TailscaleTicket { 0 }
        assertTrue(check.offer(token))
        assertFalse(check.permitStop(false))
        assertNotNull(check.takeLogin())
        assertTrue(check.permitStop(false))
        assertFalse(check.permitStop(false))
        val denied = TailscaleTicket { 0 }
        assertTrue(denied.offer(token))
        assertNotNull(denied.takeLogin())
        assertFalse(denied.permitStop(true))
        assertFalse(denied.permitStop(false))
    }

    @Test fun deadlinesCancellationAndMultiWindowCannotRearm() {
        var at = 10L
        val pending = TailscaleTicket { at }
        assertTrue(pending.offer(token))
        at += TAILSCALE_WAIT_MS
        assertNull(pending.takeLogin())
        assertFalse(pending.permitStop(false))
        val check = TailscaleTicket { at }
        assertTrue(check.offer(token))
        assertNotNull(check.takeLogin())
        check.resumed()
        assertFalse(check.permitStop(false))
        check.clear()
        assertFalse(check.current)
        assertFalse(check.offer(token))
        val retired = TailscaleTicket { at }
        assertTrue(retired.offer(token))
        retired.clear()
        assertNull(retired.takeLogin())
        val rollback = TailscaleTicket { at }
        at--
        assertFalse(rollback.offer(token))
    }
}
