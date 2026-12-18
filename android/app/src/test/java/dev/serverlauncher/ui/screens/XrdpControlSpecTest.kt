package dev.serverlauncher.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.server_launcher_core.DesktopListenerState
import uniffi.server_launcher_core.DesktopServiceStatus
import uniffi.server_launcher_core.DesktopUnitState
import uniffi.server_launcher_core.XfceSessionVisibility
import uniffi.server_launcher_core.XrdpControl

class XrdpControlSpecTest {
    @Test fun onlyStockDebianAndAnObservedApplicableStateOfferReview() {
        val bookworm = "Debian GNU/Linux 12 (bookworm)"
        val trixie = "Debian GNU/Linux 13 (trixie)"
        val inactive = observed(DesktopUnitState.INACTIVE,DesktopListenerState.NOT_OBSERVED)
        val active = observed(DesktopUnitState.ACTIVE,DesktopListenerState.LOOPBACK_OBSERVED)
        assertTrue(xrdpControls(bookworm,null).isEmpty())
        for (os in listOf(null,"Debian 12","Debian GNU/Linux 11 (bullseye)","Ubuntu 24.04 LTS"))
            assertTrue(xrdpControls(os,inactive).isEmpty())
        assertEquals(listOf(XrdpControl.START),xrdpControls(bookworm,inactive))
        assertEquals(listOf(XrdpControl.RESTART,XrdpControl.STOP),xrdpControls(trixie,active))
        assertTrue(xrdpControls(bookworm,inactive.copy(port = 5901u)).isEmpty())
        for (listener in DesktopListenerState.entries.filter { it != DesktopListenerState.NOT_OBSERVED })
            assertTrue(xrdpControls(bookworm,inactive.copy(listener = listener)).isEmpty())
        for (listener in DesktopListenerState.entries.filter { it != DesktopListenerState.LOOPBACK_OBSERVED })
            assertEquals(listOf(XrdpControl.STOP),xrdpControls(bookworm,active.copy(listener = listener)))
        for (state in DesktopUnitState.entries.filter { it != DesktopUnitState.ACTIVE && it != DesktopUnitState.INACTIVE })
            assertTrue(xrdpControls(trixie,active.copy(service = state)).isEmpty())
    }

    private fun observed(state: DesktopUnitState, listener: DesktopListenerState) =
        DesktopServiceStatus(3389u,false,false,state,DesktopUnitState.ACTIVE,XfceSessionVisibility(false,false),listener)
}
