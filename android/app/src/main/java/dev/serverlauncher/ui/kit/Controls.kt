package dev.serverlauncher.ui.kit

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.ui.theme.*

@Composable
fun SearchField(value: String, placeholder: String, onValue: (String) -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().background(SurfaceColor, CircleShape).heightIn(min = 48.dp)
        .padding(horizontal = 14.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Glyph(R.drawable.ic_search, Dim)
        BasicTextField(value, onValue, Modifier.weight(1f), singleLine = true,
            textStyle = type(14).copy(color = Ink), cursorBrush = SolidColor(Accent),
            decorationBox = { input ->
                Box {
                    if (value.isEmpty()) Text(placeholder, style = type(14), color = Dim)
                    input()
                }
            })
        trailing()
    }
}

@Composable
fun SegmentedTabs(labels: List<String>, selected: Int, select: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().background(Inset, CircleShape).padding(4.dp)) {
        labels.forEachIndexed { i, label ->
            val active = i == selected
            Box(Modifier.weight(1f).heightIn(min = 38.dp).clip(CircleShape)
                .background(if (active) Segment else Inset)
                .selectable(active, role = Role.Tab) { select(i) }, Alignment.Center) {
                Text(label, style = if (active) type(13,600) else Body, color = if (active) Ink else Dim)
            }
        }
    }
}

@Composable
fun FieldRow(label: String, value: String, last: Boolean = false, onValue: ((String) -> Unit)? = null,
             onClick: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) {
    Column(Modifier.tap(onClick).padding(horizontal = 18.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = if (onValue == null) 67.dp else 66.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                Text(label, style = type(12), color = Dim)
                if (onValue == null) Text(value, style = type(15), color = Ink)
                else BasicTextField(value, onValue, Modifier.fillMaxWidth(), singleLine = true,
                    textStyle = type(15).copy(color = Ink), cursorBrush = SolidColor(Accent))
            }
            trailing()
        }
        if (!last) Spacer(Modifier.fillMaxWidth().height(1.dp).background(DividerColor))
    }
}

@Composable
fun ToggleRow(icon: Int, title: String, subtitle: String, checked: Boolean, change: (Boolean) -> Unit) {
    ListRow(icon, title, subtitle, onClick = { change(!checked) }) {
        androidx.compose.material3.Switch(checked, null, colors = androidx.compose.material3.SwitchDefaults.colors(
            checkedTrackColor = Accent, checkedThumbColor = Ink, uncheckedTrackColor = Neutral,
            uncheckedThumbColor = Dim, uncheckedBorderColor = Neutral))
    }
}

@Composable
fun KeyValueCard(vararg pairs: Pair<String,String>, highlight: Tone? = null) = Card {
    Column(Modifier.padding(18.dp,9.dp)) {
        pairs.forEachIndexed { i, (label,value) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), color = Dim, style = Body)
                Text(value, color = if (i == pairs.lastIndex && highlight != null) highlight.fg else Ink, style = type(14,600))
            }
        }
    }
}

@Composable
fun BottomActions(primary: String, run: () -> Unit, secondary: String? = null, cancel: (() -> Unit)? = null,
                  danger: Boolean = false, icon: Int? = null, secondaryIcon: Int? = null) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
        if (secondary != null && cancel != null) Row(Modifier.weight(1f).clip(CircleShape).background(Secondary)
            .clickable(onClick = cancel).heightIn(min = 48.dp), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
            if (secondaryIcon != null) Glyph(secondaryIcon, Ink, 17)
            Text(secondary, style = type(14,600), color = Ink)
        }
        val color = if (danger) Red else Ink
        Row(Modifier.weight(1f).clip(CircleShape).background(if (danger) Tone.Danger.bg else Primary)
            .clickable(onClick = run).heightIn(min = 48.dp), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            Alignment.CenterVertically) {
            if (icon != null) Glyph(icon, color, 17)
            Text(primary, style = type(14,600), color = color)
        }
    }
}
