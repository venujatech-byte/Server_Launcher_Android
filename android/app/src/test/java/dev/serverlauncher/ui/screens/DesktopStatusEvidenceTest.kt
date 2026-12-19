package dev.serverlauncher.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class DesktopStatusEvidenceTest {
    @Test fun onlyPositiveTigerVncPackageMetadataMeansInstalled() {
        for (dpkg in listOf(null,false,true)) {
            assertEquals(DesktopPackageEvidence.NotChecked,desktopPackageEvidence(false,false,dpkg))
            assertEquals(DesktopPackageEvidence.Unknown,desktopPackageEvidence(true,true,dpkg))
        }
        assertEquals(DesktopPackageEvidence.Unknown,desktopPackageEvidence(false,true,false))
        assertEquals(DesktopPackageEvidence.Unknown,desktopPackageEvidence(false,true,null))
        assertEquals(DesktopPackageEvidence.InstalledDpkg,desktopPackageEvidence(false,true,true))
    }

    @Test fun unavailableIsNotMatchedAndARefreshedVisitRejectsOldResults() {
        val first = DesktopHandshakeVisit()
        val pending = first.observed(first.token,DesktopHandshake.Checking)
        assertEquals(DesktopHandshake.Checking,pending.outcome)
        val unavailable = pending.observed(first.token,DesktopHandshake.Unavailable)
        assertEquals(DesktopHandshake.Unavailable,unavailable.outcome)
        val refreshed = DesktopHandshakeVisit()
        assertNotSame(first.token,refreshed.token)
        assertSame(refreshed,refreshed.observed(first.token,DesktopHandshake.Matched))
        assertEquals(DesktopHandshake.NotTested,refreshed.outcome)
        assertEquals(DesktopHandshake.Matched,refreshed.observed(refreshed.token,DesktopHandshake.Matched).outcome)
    }
}
