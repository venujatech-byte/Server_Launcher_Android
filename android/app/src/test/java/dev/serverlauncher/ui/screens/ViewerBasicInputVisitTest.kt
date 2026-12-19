package dev.serverlauncher.ui.screens

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerBasicInputVisitTest {
    @Test fun aCapturedCallbackNeverRearmsAfterFocusReturns() {
        val old = ViewerBasicInputVisit()
        assertTrue(old.admits { true })
        old.retire()
        assertFalse(old.admits { error("A retired callback never queries the new owner's focus") })
        assertTrue(ViewerBasicInputVisit().admits { true })
    }

    @Test fun aCurrentCallbackStillRequiresTheActualForeground() {
        val current = ViewerBasicInputVisit()
        assertFalse(current.admits { false })
        assertTrue(current.admits { true })
    }
}
