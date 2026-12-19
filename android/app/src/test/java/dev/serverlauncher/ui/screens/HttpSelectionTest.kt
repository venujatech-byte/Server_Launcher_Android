package dev.serverlauncher.ui.screens

import dev.serverlauncher.data.HttpTemplate
import org.junit.Assert.*
import org.junit.Test

class HttpSelectionTest {
    private val health = HttpTemplate("API health", "GET", "https://fixture.invalid/health")
    private val orders = HttpTemplate("API orders", "POST", "https://fixture.invalid/orders")
    private val draft = HttpTemplate("New project", "GET", "https://fixture.invalid/draft")
    private val saved = listOf(health, orders, draft)
    private val statuses = linkedMapOf(health to HttpStatus(204, 37), orders to HttpStatus(503, 12))

    @Test fun latestResponseAndOpenTargetUseOnlyTheVisibleExactRoutes() {
        val all = visibleHttpRoutes(saved, statuses, HttpRouteFilter())
        assertEquals(orders, all.latest?.route)
        val filtered = visibleHttpRoutes(saved, statuses, HttpRouteFilter(" API ", "GET"))
        assertEquals(listOf(health), filtered.rows)
        assertEquals(HttpRouteStatus(health, HttpStatus(204, 37)), filtered.latest)
        assertEquals(orders, visibleHttpRoutes(saved, statuses, HttpRouteFilter("/orders")).latest?.route)
    }

    @Test fun anUnrunOrEmptyFilteredListDoesNotShowAnotherRoutesResponse() {
        val unrun = visibleHttpRoutes(saved, statuses, HttpRouteFilter("DRAFT"))
        assertEquals(listOf(draft), unrun.rows)
        assertNull(unrun.latest)
        val empty = visibleHttpRoutes(saved, statuses, HttpRouteFilter("/health", "POST"))
        assertTrue(empty.rows.isEmpty())
        assertNull(empty.latest)
    }

    @Test fun equalNamesWithAnEditedMethodOrEndpointDoNotInheritAResponse() {
        val replaced = health.copy(address = "https://fixture.invalid/ready")
        assertNull(visibleHttpRoutes(listOf(replaced), statuses, HttpRouteFilter("API")).latest)
        val methodChanged = health.copy(method = "HEAD")
        assertNull(visibleHttpRoutes(listOf(methodChanged), statuses, HttpRouteFilter("API")).latest)
        assertEquals(health, visibleHttpRoutes(listOf(health), statuses, HttpRouteFilter()).latest?.route)
    }
}
