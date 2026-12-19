package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.InterfaceTraffic
import dev.serverlauncher.data.NetworkTrafficDetails
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.Glyph
import dev.serverlauncher.ui.kit.Sparkline
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.PanelRow

@Composable
internal fun NetworkTrafficHero(detail: NetworkTrafficDetails, waiting: Boolean) {
    val active = detail.selected
    val unavailable = s(if (waiting) R.string.monitor_sampling else R.string.monitor_metric_unavailable)
    val peak = remember(detail.downloadSamples) { detail.downloadSamples.maxByOrNull { it.bytes } }
    val plotted = remember(detail.downloadSamples) { detail.downloadSamples.map { it.bytes.toFloat() } }
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Card(radius = 20) {
            Column(Modifier.padding(15.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s(R.string.monitor_traffic_interface),style = Label,color = Muted)
                Text(detail.selectedName?.let { readableOutput(it.take(160)) } ?: unavailable,style = Label,color = Ink)
                TrafficPairLayout { receiveModifier, transmitModifier ->
                    TrafficValue(R.string.monitor_traffic_download,active?.rates?.receive?.display,Green,receiveModifier)
                    TrafficValue(R.string.monitor_traffic_upload,active?.rates?.transmit?.display,Blue,transmitModifier)
                }
                if (peak != null && plotted.size >= 2) {
                    // A real zero-origin scale. If the interface was entirely idle,
                    // the caption reports zero and the measured line stays at zero.
                    Sparkline(plotted,Green,ceiling = peak.bytes.toFloat())
                    Text(s(R.string.monitor_traffic_rate_history,plotted.size,peak.display),style = Small,color = Muted)
                } else if (active != null && active.rates == null)
                    Text(s(R.string.monitor_traffic_rate_missing),style = Small,color = Muted)
                else if (active == null && detail.selectedName != null && detail.interfaces.isNotEmpty())
                    Text(s(R.string.monitor_traffic_pick_other),style = Small,color = Muted)
            }
        }
        if (active != null) TrafficTotals(active.totals.receive.display,active.totals.transmit.display)
    }
}

@Composable
internal fun AppTrafficTotals(rows: List<PanelRow>) {
    // Phone rows are already formatted by Android for this app's UID only.
    val received = rows.firstOrNull { it.id == "rx" }?.subtitle?.takeIf { it.isNotBlank() }
    val sent = rows.firstOrNull { it.id == "tx" }?.subtitle?.takeIf { it.isNotBlank() }
    TrafficTotals(received,sent)
}

@Composable
private fun TrafficTotals(received: String?,sent: String?) {
    TrafficPairLayout { receiveModifier, transmitModifier ->
        Card(receiveModifier,radius = 16) {
            TrafficValue(R.string.monitor_received,received,Ink,Modifier.padding(12.dp))
        }
        Card(transmitModifier,radius = 16) {
            TrafficValue(R.string.monitor_sent,sent,Ink,Modifier.padding(12.dp))
        }
    }
}

@Composable
private fun TrafficValue(label: Int,value: String?,color: Color,modifier: Modifier) {
    Column(modifier,verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(s(label),style = Small,color = Muted)
        Text(value ?: s(R.string.monitor_metric_unavailable),style = if (value != null) Label else Small,
            color = if (value != null) color else Muted)
    }
}

@Composable
private fun TrafficPairLayout(pair: @Composable (Modifier,Modifier) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= (240 * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) { pair(Modifier.weight(1f),Modifier.weight(1f)) }
        } else Column(verticalArrangement = Arrangement.spacedBy(9.dp)) { pair(Modifier.fillMaxWidth(),Modifier.fillMaxWidth()) }
    }
}

@Composable
internal fun NetworkInterfaceRow(value: InterfaceTraffic, selected: Boolean, enabled: Boolean, choose: () -> Unit) {
    Card(Modifier.fillMaxWidth().selectable(selected = selected,enabled = enabled,role = Role.RadioButton,onClick = choose),
        color = if (selected) Secondary else SurfaceColor,radius = 14) {
        Row(Modifier.padding(12.dp),Arrangement.spacedBy(8.dp),Alignment.CenterVertically) {
            Glyph(R.drawable.ic_sensor_data,if (selected) Green else Muted,18)
            Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(readableOutput(value.name.take(160)),style = Label,color = Ink,maxLines = 1,overflow = TextOverflow.Ellipsis)
                Text(s(R.string.monitor_traffic_interface_amounts,value.totals.receive.display,value.totals.transmit.display),
                    style = Small,color = Muted)
            }
        }
    }
}
