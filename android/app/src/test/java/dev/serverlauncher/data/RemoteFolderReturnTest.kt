package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class RemoteFolderReturnTest {
    private val hint = RemoteFolderReturn("/srv/demo", "original route", 5L)

    @Test fun exactUnlockedRouteOnlyAndNoPathInDiagnostics() {
        assertTrue(hint.matches("original route", 5L, protectedRoute = false))
        assertFalse(hint.matches("changed route", 5L, protectedRoute = false))
        assertFalse(hint.matches("original route", null, protectedRoute = false))
        assertFalse(hint.matches("original route", 6L, protectedRoute = false))
        assertFalse(hint.matches("original route", 5L, protectedRoute = true))
        assertFalse(hint.toString().contains(hint.path))
    }
}
