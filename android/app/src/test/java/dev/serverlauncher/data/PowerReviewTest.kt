package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class PowerReviewTest {
    private val pin = "SHA256:" + "A".repeat(43)
    private val route = PowerRoute("fixture", "demo", "example.invalid", 22, pin, true)
    private val command = "synthetic-preview"
    private val text = "demo@[example.invalid]:22\n$pin\n\n$command"
    private class Ticket : AutoCloseable {
        var closed = 0
        override fun close() { closed++ }
    }

    @Test fun previewMustDescribeTheSameUserHostPortPinAndCommand() {
        assertTrue(route.matches(text, command))
        assertFalse(route.matches("$text\nmore text", command))
        assertFalse(route.matches(text, "different"))
        for (other in listOf(route.copy(port = 23), route.copy(address = "other.invalid"),
            route.copy(user = "someone"), route.copy(fingerprint = pin.dropLast(1) + "B"))) {
            assertFalse(other.matches(text, command))
        }
        for (bad in listOf("bad\u202ename", "two\nlines", "de mo", "demo]", "")) {
            assertFalse(route.copy(user = bad).matches(text.replace("demo@", "$bad@"), command))
        }
    }

    @Test fun cancelledAuthenticationPauseOrReconnectionCannotReuseTheTicket() {
        val session = Any()
        for (change in 0..5) {
            val ticket = Ticket()
            val review = PowerReview(route, session, text, 10, ticket)
            if (change == 0) review.retire()
            val current = when (change) {
                1 -> route.copy(workspace = "another")
                2 -> route.copy(restart = false)
                else -> route
            }
            val owner = if (change == 3) Any() else session
            val now = if (change == 4) 10 + ReviewGate.WINDOW else 11L
            assertNull(review.admit(now, current, owner, change != 5))
            assertNull(review.admit(12, route, session, true))
            review.retire()
            assertEquals(1, ticket.closed)
        }
    }

    @Test fun onlyTheExplicitConfirmingCallerTakesOwnership() {
        val session = Any()
        val ticket = Ticket()
        val review = PowerReview(route, session, text, 10, ticket)
        assertSame(ticket, review.admit(11, route, session, true))
        assertNull(review.admit(12, route, session, true))
        review.retire()
        assertEquals(0, ticket.closed)
        ticket.close()
        assertEquals(1, ticket.closed)
    }
}
