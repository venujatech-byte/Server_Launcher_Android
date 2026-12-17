package dev.serverlauncher.ui.kit

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.ui.theme.*

@Composable
fun Glyph(id: Int, tint: Color = Muted, size: Int = 20, description: String? = null) =
    Icon(ImageVector.vectorResource(id), description, Modifier.size(size.dp), tint)

fun Modifier.tap(action: (() -> Unit)?) = if (action == null) this else clickable(role = Role.Button, onClick = action)

@Composable
fun Card(modifier: Modifier = Modifier, color: Color = SurfaceColor, radius: Int = 20,
         content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(radius.dp)).background(color), content = content)
}

@Composable
fun Badge(icon: Int, tone: Tone, size: Int = 36) {
    Box(Modifier.size(size.dp).background(tone.bg, CircleShape), Alignment.Center) {
        Glyph(icon, tone.fg, if (size == 36) 18 else 24)
    }
}

@Composable
fun StatusChip(text: String, tone: Tone, dot: Boolean = true) {
    Row(Modifier.background(tone.bg, CircleShape).padding(horizontal = 10.dp).heightIn(min = 27.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        if (dot) Box(Modifier.size(6.dp).background(tone.fg, CircleShape))
        Text(text, color = tone.fg, style = Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun ListRow(icon: Int, title: String, subtitle: String, tone: Tone = Tone.Info,
            onClick: (() -> Unit)? = null, large: Boolean = false, wrapTitle: Boolean = false,
            trailing: @Composable () -> Unit = { if (onClick != null) Glyph(R.drawable.ic_chevron_right, Dim, 16) }) {
    Row(Modifier.fillMaxWidth().heightIn(min = if (large) 86.dp else 64.dp).tap(onClick)
        .padding(horizontal = if (large) 19.dp else 16.dp, vertical = 6.dp),
        Arrangement.spacedBy(if (large) 15.dp else 12.dp), Alignment.CenterVertically) {
        Badge(icon, tone, if (large) 48 else 36)
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
            Text(title, Modifier.offset(y = if (large) (-3).dp else 0.dp), style = if (large) type(17, 700) else Label, color = Ink,
                maxLines = if (wrapTitle) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = Body, color = if (large) Muted else Dim,
                // Help and security controls must not hide their implications behind an ellipsis.
                maxLines = if (onClick == null) 12 else 4, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

@Composable
fun Rows(content: @Composable ColumnScope.() -> Unit) = Card {
    Column(Modifier.padding(vertical = 4.dp), content = content)
}

@Composable
fun SectionHeader(title: String, action: String? = null, onClick: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).padding(start = 4.dp).semantics { heading() }, style = Section, color = Ink)
        if (action != null && onClick != null) {
            Box(Modifier.tap(onClick).sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = 4.dp),
                Alignment.Center) { Text(action, color = Blue, style = type(13, 600)) }
        }
    }
}

@Composable
fun QuickTile(icon: Int, label: String, tint: Color, modifier: Modifier, onClick: () -> Unit) {
    BoxWithConstraints(modifier.clip(RoundedCornerShape(18.dp)).background(SurfaceColor).tap(onClick)) {
        val compact = maxWidth < 105.dp * LocalDensity.current.fontScale
        Column(Modifier.fillMaxWidth().heightIn(min = 84.dp)
            .padding(horizontal = if (compact) 8.dp else 14.dp, vertical = 14.dp), Arrangement.SpaceBetween) {
            Glyph(icon, tint, 22)
            Text(label, Modifier.padding(top = 6.dp), color = Ink, style = type(13, 600))
        }
    }
}

@Composable
fun StatTile(label: String, value: String, modifier: Modifier, color: Color = Ink, singleLine: Boolean = false) {
    Card(modifier, radius = 18) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val inset = if (maxWidth < 106.dp * LocalDensity.current.fontScale) 8.dp else 15.dp
            Column(Modifier.heightIn(min = 89.dp).padding(inset, 16.dp, inset, 18.dp), Arrangement.SpaceBetween) {
                Text(label, color = Dim, style = Body)
                Text(value, color = color, style = if (singleLine) type(22, 700) else Title,
                    maxLines = if (singleLine) 1 else Int.MAX_VALUE,
                    overflow = if (singleLine) TextOverflow.Ellipsis else TextOverflow.Clip)
            }
        }
    }
}

@Composable
fun InfoBanner(tone: Tone, title: String, body: String, icon: Int = R.drawable.ic_shield) {
    Row(Modifier.fillMaxWidth().background(tone.bg, RoundedCornerShape(18.dp))
        .heightIn(min = 86.dp).padding(16.dp, 14.dp, 15.dp, 8.dp), Arrangement.spacedBy(13.dp)) {
        Glyph(icon, tone.fg)
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(title, style = type(14,600), color = tone.fg)
            Text(body, style = type(14), color = Muted)
        }
    }
}
