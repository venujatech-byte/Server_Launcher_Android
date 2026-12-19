package dev.serverlauncher.ui.kit

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.ui.theme.*

@Composable
fun ScreenScaffold(title: String, subtitle: String, onBack: () -> Unit,
                   leading: Int = R.drawable.ic_arrow_left, trailing: @Composable () -> Unit = {}, actions: @Composable () -> Unit = {},
                   scroll: Boolean = true, flushBottom: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Background), contentAlignment = Alignment.TopCenter) {
        val compact = maxHeight < 440.dp
        Column(Modifier.widthIn(max = 840.dp).fillMaxSize().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 48.dp else 76.dp)
                .padding(bottom = if (compact) 0.dp else 11.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onBack, Modifier.offset(x = (-8).dp)) {
                    Glyph(leading, Ink, 22, stringResource(if (leading == R.drawable.ic_arrow_left) R.string.back else R.string.workspaces))
                }
                Column(Modifier.weight(1f).padding(start = 1.dp), Arrangement.spacedBy(if (compact) 0.dp else 7.dp)) {
                    Text(title, Modifier.semantics { heading() }, color = Ink, style = if (compact) Section else Title,
                        maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, color = Muted, style = Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box(Modifier.offset(x = 4.dp)) { trailing() }
            }
            Column(Modifier.weight(1f).then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(bottom = if (flushBottom && !scroll) 0.dp else if (compact) 6.dp else 18.dp), content = content)
            actions()
            if (!flushBottom) Spacer(Modifier.height(if (compact) 4.dp else 24.dp))
        }
    }
}

@Composable
fun Stepper(labels: List<String>, current: Int) {
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
        labels.forEachIndexed { i, text ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f).height(2.dp).background(when {
                        i == 0 -> Background
                        i <= current -> Accent
                        else -> DividerColor
                    }))
                    Box(Modifier.size(26.dp).background(if (i <= current) Primary else Neutral, CircleShape),
                        Alignment.Center) {
                        if (i < current) Glyph(R.drawable.ic_check, OnPrimary, 16)
                        else Text((i+1).toString(), style = Small, color = if (i == current) OnPrimary else Idle)
                    }
                    Spacer(Modifier.weight(1f).height(2.dp).background(when {
                        i == labels.lastIndex -> Background
                        i < current -> Accent
                        else -> DividerColor
                    }))
                }
                Spacer(Modifier.height(6.dp))
                Text(text, color = if (i == current) Blue else Idle, style = Small)
            }
        }
    }
}

@Composable
fun MonoBlock(header: String, lines: List<String>, copy: () -> Unit) = Card(color = Inset) {
    Column(Modifier.heightIn(min = 120.dp).padding(horizontal = 18.dp, vertical = 5.dp)) {
        Row(Modifier.offset(y = (-5).dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).background(Green, CircleShape))
            Text(header, Modifier.weight(1f).padding(start = 10.dp), style = Small, color = Muted)
            IconButton(copy) { Glyph(R.drawable.ic_copy, Dim, 17, stringResource(R.string.copy)) }
        }
        for (line in lines) Text(line, Modifier.padding(bottom = 7.dp), style = Mono, color = Muted)
    }
}

@Composable
fun Sparkline(values: List<Float>, color: Color, filled: Boolean = true, ceiling: Float? = null,
              positions: List<Float>? = null) {
    Spacer(Modifier.fillMaxWidth().height(44.dp).drawWithCache {
        val stroke = Path()
        val range = (ceiling ?: values.maxOrNull() ?: 1f).coerceAtLeast(1f)
        values.forEachIndexed { i, v ->
            val x = positions?.getOrNull(i)?.let { size.width * it } ?: size.width * i / values.lastIndex.coerceAtLeast(1)
            val y = size.height * (1 - v.coerceIn(0f, range) / range)
            if (i == 0) stroke.moveTo(x,y) else stroke.lineTo(x,y)
        }
        val area = Path().apply {
            addPath(stroke)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        val style = Stroke(1.6.dp.toPx(), join = StrokeJoin.Round)
        val fill = color.copy(alpha = .09f)
        onDrawBehind {
            if (values.size >= 2) {
                if (filled) drawPath(area, fill)
                drawPath(stroke, color, style = style)
            }
        }
    })
}
