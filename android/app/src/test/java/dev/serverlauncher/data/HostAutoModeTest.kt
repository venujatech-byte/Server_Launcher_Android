package dev.serverlauncher.data

import dev.serverlauncher.ui.screens.effectiveHostAutoMode
import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.server_launcher_core.HostAutoMode

class HostAutoModeTest {
    @Test fun onlyExistingOptInCanMigrateAndNeverToTailscale() {
        assertEquals(HostAutoMode.DISABLED,effectiveHostAutoMode(null,false,true))
        assertEquals(HostAutoMode.DISABLED,effectiveHostAutoMode(null,true,false))
        assertEquals(HostAutoMode.SAVED_SSH,effectiveHostAutoMode(null,true,true))
        assertEquals(HostAutoMode.DISABLED,effectiveHostAutoMode(HostAutoMode.DISABLED,true,true))
        assertEquals(HostAutoMode.TAILSCALE,effectiveHostAutoMode(HostAutoMode.TAILSCALE,false,false))
    }
}
