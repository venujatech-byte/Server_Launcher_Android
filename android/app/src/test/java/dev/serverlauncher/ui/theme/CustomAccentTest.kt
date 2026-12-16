package dev.serverlauncher.ui.theme

import org.junit.Assert.*
import org.junit.Test

class CustomAccentTest {
    @Test fun onlySixAsciiHexDigitsCanChooseAnOpaqueColor() {
        assertEquals(0,parseAccent("000000"))
        assertEquals(0x10ABDD,parseAccent("#10aBdd"))
        assertEquals("#00A00F",0x00A00F.accentHex())
        for (invalid in listOf("", "#12fa4", "fff", "#AABBCCDD", "##BADA55", "0x1234", "BADA5Z",
            " 0A0B0C", "0A0B0C\n", "１２３４５６", "123\u202e56")) {
            assertNull(invalid,parseAccent(invalid))
        }
        assertNull(accentRoles(-1,false,listOf(0)))
        assertNull(accentRoles(0x1000000,true,listOf(0xFFFFFF)))
    }

    @Test fun exactSwatchAndAccessibleRolesRemainConsistentWithEveryTheme() {
        data class Skin(val light: Boolean, val bases: List<Int>, val ink: Int, val inset: Int)
        val skins = listOf(
            Skin(false,listOf(0x0D1017,0x181D29,0x141924,0x202737,0x090D14,0x272E3F),0xF4F6FC,0x090D14),
            Skin(true,listOf(0xF1F4FA,0xFFFFFF,0xFAFBFF,0xE1E8F3,0xE8EEF8,0xDFE6F1),0x151B2B,0xE8EEF8),
            Skin(false,listOf(0x181825,0x252536,0x1E1E2E,0x323248,0x11111B,0x36364A),0xF5F1FF,0x11111B)
        ) + (4..8).map {
            val desktop = checkNotNull(desktopPalette(it))
            Skin(desktop.light,listOf(desktop.background,desktop.surface,desktop.nav,desktop.secondary,
                desktop.inset,desktop.neutral),desktop.ink,desktop.inset)
        }
        for (skin in skins) for (rgb in listOf(0,0xFFFFFF,0x777777,0xFF0000,0x00FF00,0x0000FF,0xFEDCBA,0x123456)) {
            val roles = checkNotNull(accentRoles(rgb,skin.light,skin.bases))
            assertEquals(rgb,roles.action)
            assertTrue(accentContrast(roles.onAction,roles.action) >= 4.5)
            assertTrue(accentContrast(skin.ink,accentBlend(skin.inset,roles.link,49)) >= 4.5)
            for (surface in skin.bases) {
                assertTrue(accentContrast(roles.link,surface) >= 4.5)
                assertTrue(accentContrast(roles.link,accentBlend(surface,roles.link,49)) >= 4.5)
            }
        }
        assertEquals(0xABCDEF,checkNotNull(accentRoles(0xABCDEF,false,listOf(0))).link)
    }
}
