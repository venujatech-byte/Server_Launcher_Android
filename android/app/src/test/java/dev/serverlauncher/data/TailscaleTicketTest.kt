package dev.serverlauncher.data

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class TailscaleTicketTest {
    private val token = "0123456789ab"

    @Test fun fixedHttpsDestinationWithOnlyOneBoundedSegment() {
        for (valid in listOf(token, "1", "Server_check-2026", "f".repeat(128))) {
            val check = TailscaleTicket { 1 }
            assertTrue(check.offer(valid))
            var target: String? = null
            assertTrue(check.openLogin { target = it })
            val link = URI.create(checkNotNull(target))
            assertEquals("https",link.scheme)
            assertEquals("login.tailscale.com",link.rawAuthority)
            assertEquals("/a/" + valid,link.rawPath)
            assertEquals(-1,link.port)
            assertNull(link.userInfo)
            assertNull(link.query)
            assertNull(link.fragment)
            assertFalse(check.openLogin { error("Unexpected browser launch") })
            assertFalse(check.offer(token))
        }
    }

    @Test fun rejectsUrlsDelimitersControlCharactersAndOtherHandlers() {
        for (bad in listOf("", "f".repeat(129), ".", "..", "é" + token,
            "https://login.tailscale.com/a/" + token, "https://login.tailscale.com.evil.test/a/" + token,
            "intent://" + token, "evil@" + token, token + ".evil.test", token + "?next=1",
            token + "/more", token + "#fragment", token + "%2f", token + "\\", " " + token,
            token + "\n", token + "\u0000", token + "\u202e", token + "１", token + "+", token + "=")) {
            val check = TailscaleTicket { 9 }
            assertFalse(check.offer(bad))
            assertFalse(check.openLogin { error("Unexpected browser launch") })
            assertFalse(check.permitStop(false))
        }
    }

    @Test fun onlyAnExplicitLaunchCanParkOneUnlockedStop() {
        val check = TailscaleTicket { 0 }
        assertTrue(check.offer(token))
        assertFalse(check.permitStop(false))
        assertTrue(check.openLogin {})
        assertTrue(check.permitStop(false))
        assertFalse(check.permitStop(false))
        val denied = TailscaleTicket { 0 }
        assertTrue(denied.offer(token))
        assertTrue(denied.openLogin {})
        assertFalse(denied.permitStop(true))
        assertFalse(denied.permitStop(false))
    }

    @Test fun androidFailureDoesNotConsumeOrParkTheSameValidTicket() {
        val check = TailscaleTicket { 12 }
        assertTrue(check.offer(token))
        assertThrows(SecurityException::class.java) {
            check.openLogin {
                assertFalse(check.openLogin { error("Reentrant browser launch") })
                throw SecurityException()
            }
        }
        assertFalse(check.permitStop(false))
        assertTrue(check.openLogin { assertEquals("https://login.tailscale.com/a/" + token,it) })
        assertFalse(check.openLogin { error("Already dispatched") })
        assertTrue(check.permitStop(false))
    }

    @Test fun failedLaunchRestoresOnlyAnUnexpiredTicket() {
        var at = 1L
        val check = TailscaleTicket { at }
        assertTrue(check.offer(token))
        assertThrows(IllegalStateException::class.java) {
            check.openLogin {
                at += TAILSCALE_WAIT_MS
                throw IllegalStateException()
            }
        }
        assertFalse(check.openLogin { error("Expired ticket restored") })
        assertFalse(check.permitStop(false))
    }

    @Test fun deadlinesCancellationAndMultiWindowCannotRearm() {
        var at = 10L
        val pending = TailscaleTicket { at }
        assertTrue(pending.offer(token))
        at += TAILSCALE_WAIT_MS
        assertFalse(pending.openLogin { error("Expired ticket launched") })
        assertFalse(pending.permitStop(false))
        val check = TailscaleTicket { at }
        assertTrue(check.offer(token))
        assertTrue(check.openLogin {})
        check.resumed()
        assertFalse(check.permitStop(false))
        check.clear()
        assertFalse(check.current)
        assertFalse(check.offer(token))
        val retired = TailscaleTicket { at }
        assertTrue(retired.offer(token))
        retired.clear()
        assertFalse(retired.openLogin { error("Retired ticket launched") })
        val rollback = TailscaleTicket { at }
        at--
        assertFalse(rollback.offer(token))
    }
}
