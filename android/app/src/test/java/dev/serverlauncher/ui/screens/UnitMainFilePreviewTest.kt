package dev.serverlauncher.ui.screens

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnitMainFilePreviewTest {
    @Test fun ordinarySystemMainPathsRequireTheExactUnitName() {
        val unit = "nginx.service"
        assertTrue(mainUnitPreviewAllowed(false,unit,"/usr/lib/systemd/system/$unit"))
        assertTrue(mainUnitPreviewAllowed(false,unit,"/lib/systemd/system/$unit"))
        assertFalse(mainUnitPreviewAllowed(true,unit,"/usr/lib/systemd/system/$unit"))
        for (path in listOf(null,"/etc/systemd/system/$unit","/usr/lib/systemd/system/other.service",
            "/usr/lib/systemd/system/../$unit","/usr/lib/systemd/system/$unit.d/override.conf")) {
            assertFalse(mainUnitPreviewAllowed(false,unit,path))
        }
        assertFalse(mainUnitPreviewAllowed(false,"vnc@:1.service","/usr/lib/systemd/system/vnc@:1.service"))
    }
}
