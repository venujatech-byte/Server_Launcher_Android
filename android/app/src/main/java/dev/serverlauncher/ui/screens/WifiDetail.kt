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
import dev.serverlauncher.data.WifiDetails
import dev.serverlauncher.data.WifiReading
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.Glyph
import dev.serverlauncher.ui.kit.Sparkline
import dev.serverlauncher.ui.theme.*

@Composable
internal fun WifiHero(wifi: WifiDetails,waiting: Boolean) {
    val reading = wifi.selected
    val samples = wifi.signalSamples
    val trace = remember(samples) { wifi.chart() }
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Card(radius = 20) {
            Column(Modifier.padding(15.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s(R.string.monitor_wifi_signal),style = Label,color = Muted)
                wifi.selectedName?.let { Text(readableOutput(it),style = Body,color = Ink) }
                if (reading == null) {
                    Text(s(if (waiting) R.string.monitor_sampling else R.string.monitor_metric_unavailable),
                        style = Body,color = Muted)
                    if (wifi.selectedName != null && wifi.interfaces.isNotEmpty())
                        Text(s(R.string.monitor_wifi_pick_other),style = Small,color = Muted)
                } else {
                    Text(s(R.string.monitor_wifi_driver_value,reading.signal),style = Title,color = Blue)
                    if (trace.isNotEmpty()) {
                        Sparkline(trace,Blue,filled = false,ceiling = 1f)
                        Text(s(R.string.monitor_wifi_history,samples.size,samples.min(),samples.max()),
                            style = Small,color = Muted)
                    } else Text(s(R.string.monitor_wifi_wait_history),style = Small,color = Muted)
                }
            }
        }
        if (reading != null) BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= (260 * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    WifiMetric(R.string.monitor_wifi_quality,reading.quality,Modifier.weight(1f))
                    WifiMetric(R.string.monitor_wifi_noise,reading.noise,Modifier.weight(1f))
                }
            } else Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                WifiMetric(R.string.monitor_wifi_quality,reading.quality,Modifier.fillMaxWidth())
                WifiMetric(R.string.monitor_wifi_noise,reading.noise,Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun WifiMetric(label: Int,value: Int,modifier: Modifier) {
    Card(modifier,radius = 16) {
        Column(Modifier.padding(12.dp),verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(s(label),style = Small,color = Muted)
            Text(s(R.string.monitor_wifi_driver_value,value),style = Label,color = Ink)
        }
    }
}

@Composable
internal fun WifiInterfaceRow(reading: WifiReading,selected: Boolean,enabled: Boolean,choose: () -> Unit) {
    Card(Modifier.fillMaxWidth().selectable(selected = selected,enabled = enabled,role = Role.RadioButton,onClick = choose),
        color = if (selected) Secondary else SurfaceColor,radius = 14) {
        Row(Modifier.padding(12.dp),Arrangement.spacedBy(8.dp),Alignment.CenterVertically) {
            Glyph(R.drawable.ic_sensor_wifi,if (selected) Blue else Muted,18)
            Text(readableOutput(reading.name),Modifier.weight(1f),style = Label,color = Ink,maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}
