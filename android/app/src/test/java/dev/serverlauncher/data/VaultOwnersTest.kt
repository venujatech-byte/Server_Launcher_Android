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
}
