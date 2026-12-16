package dev.serverlauncher.ui.theme

internal data class DesktopPalette(
    val light: Boolean = false,
    val background: Int, val surface: Int, val nav: Int, val secondary: Int,
    val divider: Int, val inset: Int, val neutral: Int,
    val ink: Int, val muted: Int, val dim: Int,
    val primary: Int, val onPrimary: Int, val link: Int,
    val green: Int, val purple: Int, val cyan: Int, val orange: Int, val red: Int
)

// Keep IDs 0–3 for the original Android choices. Surfaces and primary accents come
// from Linux materaudit 1ba7a3c:shared/theme.rs. Some small-text/status colours are
// adjusted for contrast on Android's tinted chips and secondary surfaces.
private val presets = listOf(
    DesktopPalette( // Nocturnal Command
        background = 0x111117, surface = 0x181922, nav = 0x0C0C11, secondary = 0x232530,
        divider = 0x1F202C, inset = 0x101117, neutral = 0x151620,
        ink = 0xF1F5F9, muted = 0xCBD5E1, dim = 0x94A3B8,
        primary = 0xC4C0FF, onPrimary = 0x181922, link = 0xC4C0FF,
        green = 0x4ADE80, purple = 0xC4C0FF, cyan = 0x38BDF8, orange = 0xFCD34D, red = 0xF87575
    ),
    DesktopPalette( // Catppuccin Latte
        light = true,
        background = 0xEFF1F5, surface = 0xFFFFFF, nav = 0xDCE0E8, secondary = 0xCCD0DA,
        divider = 0xE8EBF2, inset = 0xFFFFFF, neutral = 0xDCE0E8,
        ink = 0x4C4F69, muted = 0x535566, dim = 0x545661,
        primary = 0x8839EF, onPrimary = 0xFFFFFF, link = 0x6128AA,
        green = 0x235617, purple = 0x6128AA, cyan = 0x1445A7, orange = 0x7C3605, red = 0x930A28
    ),
    DesktopPalette( // Dracula
        background = 0x282A36, surface = 0x343746, nav = 0x191A22, secondary = 0x44475A,
        divider = 0x44475A, inset = 0x191A22, neutral = 0x21222C,
        ink = 0xF8F8F2, muted = 0xD7DAE2, dim = 0xB2BAD2,
        primary = 0xBD93F9, onPrimary = 0x282A36, link = 0xDFCAFC,
        green = 0x50FA7B, purple = 0xDFCAFC, cyan = 0x8BE9FD, orange = 0xFFC88C, red = 0xFFC5C5
    ),
    DesktopPalette( // Nord
        background = 0x2E3440, surface = 0x3B4252, nav = 0x232832, secondary = 0x434C5E,
        divider = 0x434C5E, inset = 0x232832, neutral = 0x282D38,
        ink = 0xECEFF4, muted = 0xD8DEE9, dim = 0xB9BFCB,
        primary = 0x88C0D0, onPrimary = 0x2E3440, link = 0xC2DFE7,
        green = 0xD0DEC4, purple = 0xCFDBE7, cyan = 0xCFDBE7, orange = 0xEFD6A3, red = 0xEED4D7
    ),
    DesktopPalette( // Tokyo Night
        background = 0x1A1B26, surface = 0x24283B, nav = 0x12121A, secondary = 0x292E42,
        divider = 0x292E42, inset = 0x12121A, neutral = 0x16161E,
        ink = 0xC0CAF5, muted = 0xA9B1D6, dim = 0x9197B2,
        primary = 0x7AA2F7, onPrimary = 0x1A1B26, link = 0x89ACF8,
        green = 0x9ECE6A, purple = 0xBC9CF7, cyan = 0x7DCFFF, orange = 0xFF9E64, red = 0xF8889D
    )
)

internal fun desktopPalette(theme: Int): DesktopPalette? = presets.getOrNull(theme - 4)
