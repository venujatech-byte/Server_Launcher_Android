package dev.serverlauncher.ui.theme

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.sp
import dev.serverlauncher.R

val Background = Color(0xFF0D1017)
val SurfaceColor = Color(0xFF181D29)
val Nav = Color(0xFF141924)
val Selected = Color(0xFF203C64)
val Secondary = Color(0xFF202737)
val DividerColor = Color(0xFF283143)
val Inset = Color(0xFF090D14)
val Segment = Color(0xFF253E61)
val Neutral = Color(0xFF272E3F)
val Primary = Color(0xFF2775DE)
val Accent = Color(0xFF3285EB)
val Ink = Color(0xFFF4F6FC)
val Muted = Color(0xFFBEC9DC)
val Dim = Color(0xFF9CAAC2)
val Idle = Color(0xFFB6C0D3)
val Green = Color(0xFF53E0B2)
val Blue = Color(0xFF75B4FF)
val Purple = Color(0xFFB7A1FF)
val Cyan = Color(0xFF67D9E8)
val Orange = Color(0xFFF7BC66)
val Red = Color(0xFFFF8E91)

enum class Tone(val fg: Color, val bg: Color) {
    Info(Blue, Color(0xFF1B314E)), Good(Green, Color(0xFF15382F)),
    Warn(Orange, Color(0xFF3B2F22)), Danger(Red, Color(0xFF3D232C)),
    Violet(Purple, Color(0xFF302949)), Aqua(Cyan, Color(0xFF17323D)), Quiet(Dim, Neutral)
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
fun LauncherTheme(content: @Composable () -> Unit) {
    MaterialTheme(darkColorScheme(background = Background, surface = SurfaceColor, primary = Blue,
        onSurface = Ink, onBackground = Ink, error = Red)) {
        Surface(color = Background, contentColor = Ink, content = content)
    }
}
