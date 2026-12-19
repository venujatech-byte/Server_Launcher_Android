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
import dev.serverlauncher.data.DiskDevice
import dev.serverlauncher.data.DiskIoDetails
import dev.serverlauncher.data.formatStorageBytes
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.Glyph
import dev.serverlauncher.ui.kit.Sparkline
import dev.serverlauncher.ui.theme.*

@Composable
internal fun DiskIoHero(detail: DiskIoDetails,waiting: Boolean) {
    val active = detail.rate
    val samples = detail.samples
    val positions = remember(samples) { detail.timePositions }
    val points = remember(samples) { samples.map { it.read.toFloat() } }
    Card(radius = 20) {
        Column(Modifier.padding(15.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val device = detail.selectedDevice
            if (device != null) DiskIdentity(device)
            else Text(s(R.string.monitor_disk_devices),style = Label,color = Muted)
            if (active == null) {
                Text(s(if (waiting) R.string.monitor_sampling else if (device == null || detail.selected == null)
                    R.string.monitor_metric_unavailable else R.string.monitor_disk_pair_missing),style = Body,color = Muted)
            } else {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (maxWidth >= (230 * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DiskRateValue(R.string.monitor_disk_read,active.read,Orange,Modifier.weight(1f))
                            DiskRateValue(R.string.monitor_disk_write,active.write,Blue,Modifier.weight(1f))
                        }
                    } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        DiskRateValue(R.string.monitor_disk_read,active.read,Orange)
                        DiskRateValue(R.string.monitor_disk_write,active.write,Blue)
                    }
                }
                Text(s(R.string.monitor_disk_pair_elapsed,(active.end.centiseconds - active.start.centiseconds).toDouble() / 100),
                    style = Small,color = Muted)
                if (positions.isNotEmpty()) {
                    val peak = samples.maxOf { it.read }
                    val sinceFirst = (samples.last().end.centiseconds - samples.first().end.centiseconds).toDouble() / 100
                    Sparkline(points,Orange,ceiling = peak.toFloat(),positions = positions)
                    Text(s(R.string.monitor_disk_trend,samples.size,sinceFirst,s(R.string.monitor_disk_rate,formatStorageBytes(peak))),
                        style = Small,color = Muted)
                }
            }
        }
    }
}

@Composable
private fun DiskRateValue(label: Int,value: ULong,color: Color,modifier: Modifier = Modifier) {
    Column(modifier,verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(s(label),style = Small,color = Muted)
        Text(s(R.string.monitor_disk_rate,formatStorageBytes(value)),style = Label,color = color)
    }
}

@Composable
private fun DiskIdentity(device: DiskDevice) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(readableOutput(device.name.take(160)),style = Label,color = Ink,maxLines = 1,overflow = TextOverflow.Ellipsis)
        Text(s(R.string.monitor_disk_identity,device.major.toLong(),device.minor.toLong()),style = Small,color = Muted)
    }
}

@Composable
internal fun DiskIoDeviceRow(device: DiskDevice,selected: Boolean,enabled: Boolean,choose: () -> Unit) {
    Card(Modifier.fillMaxWidth().selectable(selected = selected,enabled = enabled,role = Role.RadioButton,onClick = choose),
        color = if (selected) Secondary else SurfaceColor,radius = 14) {
        Row(Modifier.padding(12.dp),Arrangement.spacedBy(8.dp),Alignment.CenterVertically) {
            Glyph(R.drawable.ic_database,if (selected) Orange else Muted,18)
            DiskIdentity(device)
        }
    }
}
