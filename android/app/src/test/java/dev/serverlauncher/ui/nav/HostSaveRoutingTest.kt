package dev.serverlauncher.ui.nav

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.server_launcher_core.HostConfig

class HostSaveRoutingTest {
    private val keyless = HostConfig("fixture", "Saved host", "host.test.invalid", 22u,
        "demo", "", true, false, 30u, false)

    @Test fun verifiedPort22HostCanChooseTailscaleInOverview() {
        assertTrue(showHostAfterSave(Page.Home, keyless.copy(port = 2222u)))
        assertTrue(showHostAfterSave(Page.Overview, keyless))
        assertTrue(showHostAfterSave(Page.Add, keyless))
        assertFalse(showHostAfterSave(Page.Overview, keyless.copy(port = 2222u)))
        assertFalse(showHostAfterSave(Page.Overview, null))
    }

    @Test fun regularEditsKeepTheirExistingDestination() {
        assertFalse(showHostAfterSave(Page.General, keyless))
        assertFalse(showHostAfterSave(Page.Ssh, keyless))
        assertTrue(showHostAfterSave(Page.General, keyless.copy(port = 2222u, passwordAuth = true)))
    }
}
