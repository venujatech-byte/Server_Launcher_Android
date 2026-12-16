package dev.serverlauncher.ui.theme

import androidx.compose.material3.*
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat
import dev.serverlauncher.ui.nav.Appearance
import dev.serverlauncher.ui.nav.FOLLOW_ANDROID_THEME
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.sp
import dev.serverlauncher.R

private data class Palette(val mode: Int, val action: Color, val link: Color,
                           val desktop: DesktopPalette? = null, val onAction: Color = Color.White,
                           val customized: Boolean = false)
private val LocalPalette = staticCompositionLocalOf { Palette(0, Color(0xFF205EC5), Color(0xFF75B4FF)) }

internal fun Int.rgb() = Color(this or 0xFF000000.toInt())

@Composable
@ReadOnlyComposable
private inline fun shade(pick: (DesktopPalette) -> Int, midnight: Long, light: Long, mocha: Long = midnight): Color {
    val palette = LocalPalette.current
    return palette.desktop?.let { pick(it).rgb() } ?: Color(when (palette.mode) {
        1 -> light
        2 -> mocha
        else -> midnight
    })
}

val Background @Composable get() = shade(DesktopPalette::background,0xFF0D1017,0xFFF1F4FA,0xFF181825)
val SurfaceColor @Composable get() = shade(DesktopPalette::surface,0xFF181D29,0xFFFFFFFF,0xFF252536)
val Nav @Composable get() = shade(DesktopPalette::nav,0xFF141924,0xFFFAFBFF,0xFF1E1E2E)
val Selected @Composable get() = Blue.copy(alpha = 0.18f)
val Secondary @Composable get() = shade(DesktopPalette::secondary,0xFF202737,0xFFE1E8F3,0xFF323248)
val DividerColor @Composable get() = shade(DesktopPalette::divider,0xFF283143,0xFFD4DCEB,0xFF45475A)
val Inset @Composable get() = shade(DesktopPalette::inset,0xFF090D14,0xFFE8EEF8,0xFF11111B)
val Segment @Composable get() = Blue.copy(alpha = 0.19f)
val Neutral @Composable get() = shade(DesktopPalette::neutral,0xFF272E3F,0xFFDFE6F1,0xFF36364A)
val Primary @Composable get() = LocalPalette.current.action
val OnPrimary @Composable get() = LocalPalette.current.onAction
// Follow the legible link tone for carets and focus indicators in desktop presets.
val Accent @Composable get() = LocalPalette.current.let { if (it.desktop == null && !it.customized) it.action else it.link }
val Ink @Composable get() = shade(DesktopPalette::ink,0xFFF4F6FC,0xFF151B2B,0xFFF5F1FF)
val Muted @Composable get() = shade(DesktopPalette::muted,0xFFBEC9DC,0xFF46566D,0xFFCDD6F4)
val Dim @Composable get() = shade(DesktopPalette::dim,0xFF9CAAC2,0xFF4B5C75,0xFFB4B8D3)
val Idle @Composable get() = Muted
val Green @Composable get() = shade(DesktopPalette::green,0xFF53E0B2,0xFF076246,0xFFA6E3A1)
val Blue @Composable get() = LocalPalette.current.link
val Purple @Composable get() = shade(DesktopPalette::purple,0xFFB7A1FF,0xFF5832A1,0xFFCBA6F7)
val Cyan @Composable get() = shade(DesktopPalette::cyan,0xFF67D9E8,0xFF005968,0xFF89DCEB)
val Orange @Composable get() = shade(DesktopPalette::orange,0xFFF7BC66,0xFF804000,0xFFF9E2AF)
val Red @Composable get() = shade(DesktopPalette::red,0xFFFF8E91,0xFF9D1730,0xFFF38BA8)

enum class Tone {
    Info, Good, Warn, Danger, Violet, Aqua, Quiet;
    val fg: Color @Composable get() = when (this) {
        Info -> Blue
        Good -> Green
        Warn -> Orange
        Danger -> Red
        Violet -> Purple
        Aqua -> Cyan
        Quiet -> Dim
    }
    val bg: Color @Composable get() = if (this == Quiet) Neutral else fg.copy(alpha = 0.125f)
}

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private val inter = FontFamily(listOf(400, 500, 600, 700).map {
    Font(R.font.inter, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
})
fun type(size: Int, weight: Int = 400) = TextStyle(
    fontFamily = inter, fontWeight = FontWeight(weight), fontSize = size.sp, lineHeight = (size + 5).sp
)
val Title = type(23, 700)
val Section = type(16, 700)
val Label = type(15, 600)
val Body = type(13)
val Small = type(12, 600)
val Mono = Body.copy(fontFamily = FontFamily.Monospace)

@Composable
internal fun rememberAccentRoles(rgb: Int): AccentRoles? {
    val palette = LocalPalette.current
    val light = palette.desktop?.light ?: (palette.mode == 1)
    val surfaces = listOf(Background.toArgb(),SurfaceColor.toArgb(),Nav.toArgb(),Secondary.toArgb(),
        Inset.toArgb(),Neutral.toArgb())
    return remember(rgb,surfaces,light) { accentRoles(rgb,light,surfaces) }
}

@Composable
fun LauncherTheme(options: Appearance = Appearance(), content: @Composable () -> Unit) {
    val mode = if (options.theme != FOLLOW_ANDROID_THEME) options.theme else if (isSystemInDarkTheme()) 0 else 1
    val desktop = desktopPalette(mode)
    val light = desktop?.light ?: (mode == 1)
    val context = LocalContext.current
    val device = if (Build.VERSION.SDK_INT >= 31 && options.accent == 3) dynamicLightColorScheme(context) else null
    val preset = desktop?.takeIf { options.accent !in 1..2 && device == null }
    val action = when {
        device != null -> device.primary
        options.accent == 1 -> Color(0xFF086A55)
        options.accent == 2 -> Color(0xFF6E43BB)
        preset != null -> preset.primary.rgb()
        else -> Color(0xFF205EC5)
    }
    val link = when {
        preset != null -> preset.link.rgb()
        light -> action
        device != null && Build.VERSION.SDK_INT >= 31 -> dynamicDarkColorScheme(context).primary
        options.accent == 1 -> Color(0xFF6CDAB6)
        options.accent == 2 -> Color(0xFFCFABFF)
        else -> Color(0xFF75B4FF)
    }
    val onAction = preset?.onPrimary?.rgb() ?: if (desktop != null && device != null) device.onPrimary else Color.White
    val window = LocalActivity.current?.window
    val view = LocalView.current
    SideEffect {
        if (window != null && !view.isInEditMode) WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }
    val density = LocalDensity.current
    CompositionLocalProvider(LocalPalette provides Palette(mode, action, link, desktop, onAction),
        LocalDensity provides Density(density.density, density.fontScale * (1f + options.size / 10f))) {
        val custom = options.customAccent?.let { rememberAccentRoles(it) }
        if (custom == null) LauncherSurface(light,content)
        else CompositionLocalProvider(LocalPalette provides Palette(mode,custom.action.rgb(),custom.link.rgb(),
            desktop,custom.onAction.rgb(),customized = true)) { LauncherSurface(light,content) }
    }
}

@Composable
private fun LauncherSurface(light: Boolean, content: @Composable () -> Unit) {
    val colors = if (light) lightColorScheme() else darkColorScheme()
    MaterialTheme(colors.copy(background = Background,surface = SurfaceColor,primary = Blue,
        onSurface = Ink,onBackground = Ink,error = Red)) {
        Surface(color = Background,contentColor = Ink,content = content)
    }
}
