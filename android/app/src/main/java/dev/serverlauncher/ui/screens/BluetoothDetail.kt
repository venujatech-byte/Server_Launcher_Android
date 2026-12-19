package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.BluetoothRadio
import dev.serverlauncher.data.RadioBlock
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.Glyph
import dev.serverlauncher.ui.kit.InfoBanner
import dev.serverlauncher.ui.theme.*

@Composable
internal fun BluetoothRadioSummary(radios: List<BluetoothRadio>,waiting: Boolean) {
    Card(radius = 20) {
        Column(Modifier.padding(15.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(s(R.string.monitor_bt_radio),style = Label,color = Muted)
            val unblocked = radios.count { it.block == RadioBlock.Unblocked }
            Text(when {
                waiting -> s(R.string.monitor_sampling)
                radios.isEmpty() -> s(R.string.monitor_bt_empty)
                else -> s(R.string.monitor_bt_counts,unblocked,radios.size - unblocked)
            },style = if (radios.isEmpty()) Body else Title,color = Ink)
        }
    }
}

@Composable
internal fun BluetoothRadioCard(radio: BluetoothRadio) {
    val label = when (radio.block) {
        RadioBlock.Unblocked -> R.string.monitor_bt_unblocked
        RadioBlock.Software -> R.string.monitor_bt_soft_blocked
        RadioBlock.Hardware -> R.string.monitor_bt_hard_blocked
        RadioBlock.Both -> R.string.monitor_bt_both_blocked
    }
    val color = if (radio.block == RadioBlock.Unblocked) Blue else Orange
    Card(radius = 16) {
        Row(Modifier.fillMaxWidth().padding(14.dp),Arrangement.spacedBy(9.dp),Alignment.CenterVertically) {
            Glyph(R.drawable.ic_sensor_bluetooth,color,18)
            Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(radio.id,style = Label,color = Ink)
                Text(s(label),style = Body,color = color)
            }
        }
    }
}

@Composable
internal fun BluetoothUnmeasured() {
    InfoBanner(Tone.Quiet,s(R.string.monitor_bt_not_reported),s(R.string.monitor_bt_unmeasured),R.drawable.ic_info)
}
