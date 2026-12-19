package dev.serverlauncher.ui.screens

import org.junit.Assert.*
import org.junit.Test

class UnitDropInPreviewTest {
    @Test fun exactDirectSystemDropInsOnly() {
        val unit = "nginx.service"
        val within = "/etc/systemd/system/$unit.d"
        for (root in listOf("/etc", "/usr/lib", "/lib")) {
            assertTrue(dropInPreviewAllowed(false,unit,"$root/systemd/system/$unit.d/override.conf"))
        }
        assertFalse(dropInPreviewAllowed(true,unit,"$within/override.conf"))
        for (path in listOf(null,"$within/.hidden.conf","$within/../override.conf","$within/folder/override.conf",
            "$within/odd name.conf", "$within/override.txt", "/run/systemd/system/$unit.d/override.conf",
            "/etc/systemd/system/other.service.d/override.conf")) {
            assertFalse(dropInPreviewAllowed(false,unit,path))
        }
    }
}
