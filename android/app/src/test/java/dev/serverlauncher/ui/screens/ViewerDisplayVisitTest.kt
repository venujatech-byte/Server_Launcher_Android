package dev.serverlauncher.ui.screens

import org.junit.Assert.*
import org.junit.Test

class ViewerDisplayVisitTest {
    @Test fun expandedViewAndTheNextControlVisitRejectOldCallbacks() {
        val controls = ViewerDisplayVisit()
        assertTrue(controls.admitsControls(controls))
        val expanded = controls.switchFrom(controls)
        assertTrue(expanded.expanded)
        assertFalse(expanded.admitsControls(expanded))
        assertFalse(expanded.admitsControls(controls))
        assertSame(expanded,expanded.switchFrom(controls))
        val returned = expanded.switchFrom(expanded)
        assertTrue(returned.admitsControls(returned))
        assertFalse(returned.admitsControls(controls))
        assertSame(returned,returned.switchFrom(expanded))
    }

    @Test fun aShorterWindowFitsTheWholeFrameWithoutStretchingOrCropping() {
        assertEquals(ViewerFit(224,126),fitViewerFrame(560,126,1280,720))
        assertEquals(ViewerFit(400,225),fitViewerFrame(560,225,1280,720))
        assertEquals(ViewerFit(280,158),fitViewerFrame(280,400,1280,720))
        assertEquals(ViewerFit(1,1),fitViewerFrame(20,1,1,4096))
        assertNull(fitViewerFrame(560,0,1280,720))
    }
}
