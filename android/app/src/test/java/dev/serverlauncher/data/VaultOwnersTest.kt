package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class VaultOwnersTest {
    @Test fun otherWindowsAndLatePromptsCannotTakeOverOrRetireTheNewOwner() {
        val owners = VaultOwners()
        val first = owners.state.value
        val ticket = owners.claim(first)
        assertNotEquals(0L, ticket)
        assertEquals(0L, owners.claim(first))
        assertEquals(0L, owners.claim(owners.state.value))
        assertTrue(owners.current(ticket))
        assertFalse(owners.closed(ticket))
        assertTrue(owners.beginClose(ticket))
        assertFalse(owners.current(ticket))
        assertFalse(owners.beginClose(ticket))
        assertEquals(0L, owners.claim(owners.state.value))

        assertTrue(owners.closed(ticket))
        assertEquals(0L, owners.claim(first)) // Late biometric result from the old generation.
        val next = owners.claim(owners.state.value)
        assertNotEquals(0L, next)
        assertNotEquals(ticket, next)
        assertFalse(owners.beginClose(ticket))
        assertFalse(owners.closed(ticket))
        assertTrue(owners.current(next))
    }

    @Test fun nativeCloseFailureNeverFreesAnotherWindowToOpen() {
        for (failure in listOf(UnsatisfiedLinkError("fixture"), IllegalStateException("fixture"))) {
            val owners = VaultOwners()
            val free = owners.state.value
            val ticket = owners.claim(free)
            assertTrue(owners.beginClose(ticket))
            owners.finishClose(ticket, reusable = true) { throw failure }

            val unavailable = owners.state.value
            assertEquals(VaultOwners.Phase.Unavailable, unavailable.phase)
            assertFalse(owners.current(ticket))
            assertEquals(0L, owners.claim(unavailable))
            assertEquals(0L, owners.claim(free))
            assertFalse(owners.closed(ticket))
        }
    }

    @Test fun knownStartupLinkageFailureStaysUnavailableEvenIfCloseReturns() {
        val owners = VaultOwners()
        val ticket = owners.claim(owners.state.value)
        assertTrue(owners.beginClose(ticket))
        var closed = false
        owners.finishClose(ticket, reusable = false) { closed = true }
        assertTrue(closed)
        assertEquals(VaultOwners.Phase.Unavailable, owners.state.value.phase)
        assertEquals(0L, owners.claim(owners.state.value))
    }

    @Test fun ordinaryConfirmedRetirementRemainsReusableAndStaleWorkCannotCloseIt() {
        val owners = VaultOwners()
        val ticket = owners.claim(owners.state.value)
        assertTrue(owners.beginClose(ticket))
        owners.finishClose(ticket, reusable = true) {}
        assertEquals(VaultOwners.Phase.Free, owners.state.value.phase)
        val next = owners.claim(owners.state.value)
        owners.finishClose(ticket, reusable = false) { fail("Stale retirement reached the new owner") }
        assertTrue(owners.current(next))
    }
}
