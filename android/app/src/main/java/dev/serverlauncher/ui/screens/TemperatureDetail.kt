package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.TemperatureDetails
import dev.serverlauncher.data.TemperatureFan
import dev.serverlauncher.data.TemperatureReading
import dev.serverlauncher.data.TemperatureSource
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.Glyph
import dev.serverlauncher.ui.kit.Sparkline
import dev.serverlauncher.ui.theme.*

@Composable
internal fun TemperatureHero(detail: TemperatureDetails,waiting: Boolean) {
    val latest = detail.latest
    val peak = detail.peak
    val average = detail.average
    val trace = remember(detail.points) { detail.chart() }
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Card(radius = 20) {
            Column(Modifier.padding(15.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s(R.string.monitor_temperature_current),style = Label,color = Muted)
                detail.selected?.let {
                    Text(readableOutput(it.label.take(256)),style = Body,color = Ink,maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                }
                Text(if (latest == null) s(if (waiting) R.string.monitor_sampling else R.string.monitor_metric_unavailable)
                    else s(R.string.monitor_temperature_value,latest),
                    style = if (latest != null) Title else Body,color = if (latest != null) Orange else Muted)
                if (trace.isNotEmpty()) {
                    Sparkline(trace,Orange,ceiling = 1f)
                    Text(s(R.string.monitor_history,detail.points.size),style = Small,color = Muted)
                } else if (latest != null) Text(s(R.string.monitor_temperature_wait_history),style = Small,color = Muted)
                else if (detail.selected != null && detail.readings.isNotEmpty())
                    Text(s(R.string.monitor_temperature_pick_other),style = Small,color = Muted)
            }
        }
        if (peak != null && average != null) BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fits = maxWidth >= (260 * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp
            if (fits) Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                TemperatureStatistic(R.string.monitor_temperature_peak,peak,Modifier.weight(1f))
                TemperatureStatistic(R.string.monitor_temperature_average,average,Modifier.weight(1f))
            } else Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                TemperatureStatistic(R.string.monitor_temperature_peak,peak,Modifier.fillMaxWidth())
                TemperatureStatistic(R.string.monitor_temperature_average,average,Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun TemperatureStatistic(label: Int,value: Float,modifier: Modifier) {
    Card(modifier,radius = 16) {
        Column(Modifier.padding(12.dp),verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(s(label),style = Small,color = Muted)
            Text(s(R.string.monitor_temperature_value,value),style = Label,color = Ink)
        }
    }
}

@Composable
internal fun TemperatureSensorRow(reading: TemperatureReading,selected: Boolean,enabled: Boolean,choose: () -> Unit) {
    Card(Modifier.fillMaxWidth().selectable(selected = selected,enabled = enabled,role = Role.RadioButton,onClick = choose),
        color = if (selected) Secondary else SurfaceColor,radius = 14) {
        Row(Modifier.padding(12.dp),Arrangement.spacedBy(8.dp),Alignment.CenterVertically) {
            Glyph(R.drawable.ic_sensor_thermometer,if (selected) Orange else Muted,18)
            TemperatureSourceLabel(reading.source,Modifier.weight(1f))
            Text(s(R.string.monitor_temperature_value,reading.degrees),style = Label,color = if (selected) Orange else Ink)
        }
    }
}

@Composable
internal fun TemperatureFanRow(reading: TemperatureFan) {
    Card(radius = 14) {
        Row(Modifier.padding(12.dp),Arrangement.spacedBy(8.dp),Alignment.CenterVertically) {
            TemperatureSourceLabel(reading.source,Modifier.weight(1f))
            Text(s(R.string.monitor_temperature_rpm,reading.rpm.toLong()),style = Label,color = Ink)
        }
    }
}

@Composable
private fun TemperatureSourceLabel(source: TemperatureSource,modifier: Modifier) {
    Column(modifier,verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(readableOutput(source.label.take(256)),style = Label,color = Ink,maxLines = 2,overflow = TextOverflow.Ellipsis)
        if (source.id.startsWith('/') && source.id != source.label)
            Text(readableOutput(source.id.take(256)),style = Small,color = Muted,maxLines = 1,overflow = TextOverflow.Ellipsis)
    }
}
