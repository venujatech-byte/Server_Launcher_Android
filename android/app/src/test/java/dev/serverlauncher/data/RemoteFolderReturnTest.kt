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

    @Test fun repeatedStopsKeepOnlyTheExistingCurrentHintWithoutAListing() {
        val first = folderHintAfterStop(null,"/srv/demo",5L,"original route",5L,mayRemember = true)!!
        val second = folderHintAfterStop(first,null,null,"original route",5L,mayRemember = true)
        assertSame(first,second)
        assertSame(first,folderHintAfterStop(second,null,null,"original route",5L,mayRemember = true))
        assertEquals("/srv/demo",second?.path)
        assertNull(folderHintAfterStop(null,null,null,"original route",5L,mayRemember = true))
    }

    @Test fun routeVaultOrVisibilityLossNeverCarryThePriorHintForward() {
        assertNull(folderHintAfterStop(hint,null,null,"changed route",5L,mayRemember = true))
        assertNull(folderHintAfterStop(hint,null,null,"original route",6L,mayRemember = true))
        assertNull(folderHintAfterStop(hint,null,null,"original route",null,mayRemember = true))
        assertNull(folderHintAfterStop(hint,null,null,"original route",5L,mayRemember = false))
        assertNull(folderHintAfterStop(hint,"/srv/old",6L,"original route",5L,mayRemember = true))
        assertNull(folderHintAfterStop(hint,"/srv/old",null,"original route",5L,mayRemember = true))
        assertNull(folderHintAfterStop(hint,"relative/path",5L,"original route",5L,mayRemember = true))
        val newer = folderHintAfterStop(hint,"/srv/fresh",5L,"original route",5L,mayRemember = true)
        assertNotSame(hint,newer)
        assertEquals("/srv/fresh",newer?.path)
    }
}
