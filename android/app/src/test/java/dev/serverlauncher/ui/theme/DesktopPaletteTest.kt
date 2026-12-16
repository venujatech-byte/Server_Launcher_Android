package dev.serverlauncher.ui.theme

import dev.serverlauncher.ui.nav.Appearance
import dev.serverlauncher.ui.nav.FOLLOW_ANDROID_THEME
import kotlin.math.pow
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class DesktopPaletteTest {
    @Test fun appendOnlyPreferenceIdsAndLinuxBaseAndAccent() {
        assertEquals(3,FOLLOW_ANDROID_THEME)
        assertEquals(0,Appearance().theme)
        (0..3).forEach { assertNull(desktopPalette(Appearance(theme = it).theme)) }
        val panes = (4..8).map { checkNotNull(desktopPalette(Appearance(theme = it).theme)) }
        assertEquals(listOf(0x111117,0xEFF1F5,0x282A36,0x2E3440,0x1A1B26),panes.map { it.background })
        assertEquals(listOf(0x181922,0xFFFFFF,0x343746,0x3B4252,0x24283B),panes.map { it.surface })
        assertEquals(listOf(0xC4C0FF,0x8839EF,0xBD93F9,0x88C0D0,0x7AA2F7),panes.map { it.primary })
        assertEquals(listOf(false,true,false,false,false),panes.map { it.light })
        assertNull(desktopPalette(9))
    }

    @Test fun normalTextAndChipsAreReadableAndFocusRemainsVisible() {
        for (id in 4..8) {
            val tone = checkNotNull(desktopPalette(id))
            val bases = listOf(tone.background,tone.surface,tone.nav,tone.secondary,tone.inset,tone.neutral)
            readable(id,tone.onPrimary,tone.primary,4.5)
            readable(id,tone.ink,over(tone.link,tone.nav,0.18),4.5)
            readable(id,tone.link,tone.inset,3.0)
            for (bg in bases) {
                for (text in listOf(tone.ink,tone.muted,tone.dim)) readable(id,text,bg,4.5)
                for (mark in listOf(tone.link,tone.green,tone.purple,tone.cyan,tone.orange,tone.red)) {
                    readable(id,mark,over(mark,bg,0.125),4.5)
                }
            }
        }
    }

    private fun readable(id: Int, ink: Int, surface: Int, floor: Double) {
        val a = luminance(ink)
        val b = luminance(surface)
        val contrast = (maxOf(a,b) + 0.05) / (minOf(a,b) + 0.05)
        assertTrue("Theme $id #${ink.toString(16)} on #${surface.toString(16)} = $contrast",contrast >= floor)
    }

    private fun luminance(rgb: Int) = listOf(16 to 0.2126,8 to 0.7152,0 to 0.0722).sumOf { (shift,weight) ->
        val s = ((rgb shr shift) and 255) / 255.0
        weight * if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }

    private fun over(ink: Int, bg: Int, opacity: Double) = listOf(16,8,0).fold(0) { value, shift ->
        val channel = (((ink shr shift) and 255) * opacity + ((bg shr shift) and 255) * (1 - opacity)).roundToInt()
        value or (channel shl shift)
    }
}
