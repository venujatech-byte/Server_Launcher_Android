package dev.serverlauncher.ui.screens

import android.text.format.DateUtils
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.PowerDetails
import dev.serverlauncher.data.PowerSupply
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.Glyph
import dev.serverlauncher.ui.kit.KeyValueCard
import dev.serverlauncher.ui.kit.Sparkline
import dev.serverlauncher.ui.theme.*

@Composable
internal fun PowerHero(detail: PowerDetails, local: Boolean, waiting: Boolean) {
    val current = detail.selected
    val charge = current?.charge
    val watts = current?.power
    val chart = remember(detail.samples) { detail.samples.map { it.watts } }
    val peak = remember(detail.samples) { detail.samples.maxByOrNull { it.watts } }
    val fields = mutableListOf<Pair<String,String>>()
    val name = if (local) s(R.string.monitor_phone) else detail.selectedName?.let { readableOutput(it.take(160)) }
    if (name != null) fields += s(R.string.monitor_power_source) to name
    val voltage = current?.voltage
    val cycles = current?.cycles
    val ratio = current?.capacityRatio
    val condition = current?.condition
    val temp = current?.temperature
    if (voltage != null) fields += s(R.string.monitor_voltage) to voltage
    if (cycles != null) fields += s(R.string.monitor_power_cycles) to cycles.toString()
    if (ratio != null) fields += s(R.string.monitor_power_capacity_ratio) to ratio
    if (condition != null) fields += s(R.string.monitor_power_condition) to readableOutput(condition.take(160))
    if (temp != null) fields += s(R.string.monitor_battery_temp) to temp

    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Card(radius = 20) {
            Column(Modifier.padding(15.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s(R.string.monitor_power_reported),style = Label,color = Muted)
                Text(watts?.display ?: s(if (waiting) R.string.monitor_sampling else R.string.monitor_metric_unavailable),
                    style = if (watts != null) Title else Body,color = if (watts != null) Green else Muted)
                current?.status?.let {
                    Text(readableOutput(it.take(160)),style = Body,color = Ink,maxLines = 2,overflow = TextOverflow.Ellipsis)
                }
                if (chart.size >= 2 && peak != null) {
                    Sparkline(chart,Green,ceiling = peak.watts)
                    Text(s(R.string.monitor_power_history,chart.size,peak.display),style = Small,color = Muted)
                } else if (current == null && detail.selectedName != null && detail.supplies.isNotEmpty())
                    Text(s(R.string.monitor_power_pick_other),style = Small,color = Muted)
                else if (local && current != null)
                    Text(s(R.string.monitor_power_phone_note),style = Small,color = Muted)
            }
        }
        if (current != null) Card(radius = 16) {
            Column(Modifier.padding(12.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(s(R.string.monitor_power_charge),Modifier.weight(1f),style = Label,color = Muted)
                    Text(charge?.let { s(R.string.monitor_power_percent,it) } ?: s(R.string.monitor_metric_unavailable),
                        style = Label,color = if (charge == null) Muted else Ink)
                }
                if (charge != null) LinearProgressIndicator(progress = { charge / 100f },
                    modifier = Modifier.fillMaxWidth(),color = Green,trackColor = Neutral)
                if (!local) {
                    val estimate = detail.remainingEstimate
                    Row(verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(s(R.string.monitor_power_remaining),Modifier.weight(1f),style = Body,color = Muted)
                        Text(estimate?.let { DateUtils.formatElapsedTime(it.toLong()) }
                            ?: s(if (current.driverRemainingSeconds != null) R.string.monitor_power_remaining_wait
                                else R.string.monitor_metric_unavailable),
                            style = if (estimate != null) Label else Body,color = if (estimate != null) Ink else Muted)
                    }
                }
            }
        }
        if (fields.isNotEmpty()) KeyValueCard(*fields.toTypedArray())
    }
}

@Composable
internal fun PowerSupplyRow(value: PowerSupply, selected: Boolean, enabled: Boolean, choose: () -> Unit) {
    Card(Modifier.fillMaxWidth().selectable(selected = selected,enabled = enabled,role = Role.RadioButton,onClick = choose),
        color = if (selected) Secondary else SurfaceColor,radius = 14) {
        Row(Modifier.padding(12.dp),Arrangement.spacedBy(8.dp),Alignment.CenterVertically) {
            Glyph(R.drawable.ic_sensor_battery,if (selected) Green else Muted,18)
            Text(readableOutput(value.name.take(160)),Modifier.weight(1f),style = Label,color = Ink,
                maxLines = 1,overflow = TextOverflow.Ellipsis)
            value.charge?.let { Text(s(R.string.monitor_power_percent,it),style = Label,color = Muted) }
        }
    }
}
