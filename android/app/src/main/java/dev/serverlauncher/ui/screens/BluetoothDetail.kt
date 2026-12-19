package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.BluetoothController
import dev.serverlauncher.data.BluetoothRadio
import dev.serverlauncher.data.bluetoothControllers
import dev.serverlauncher.data.RadioBlock
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.Glyph
import dev.serverlauncher.ui.kit.InfoBanner
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import uniffi.server_launcher_core.MonitorSource
import uniffi.server_launcher_core.Session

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
internal fun BluetoothControllerDetails(session: Session, visit: Int, active: Boolean, current: () -> Boolean) {
    val owns by rememberUpdatedState(current)
    key(session,visit,active) {
        var request by remember { mutableIntStateOf(0) }
        var busy by remember { mutableStateOf(false) }
        var controllers by remember { mutableStateOf(emptyList<BluetoothController>()) }
        LaunchedEffect(request) {
            if (request == 0 || !active || !owns()) return@LaunchedEffect
            try {
                // This is a suspend native read, entered only from the live UI visit.
                val sample = session.monitor(MonitorSource.BLUETOOTH_LINKS,"")
                if (owns()) controllers = bluetoothControllers(sample)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (owns()) controllers = emptyList()
            } finally {
                busy = false
            }
        }
        Card(radius = 20) {
            Column(Modifier.padding(15.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s(R.string.monitor_bt_controllers),style = Label,color = Ink)
                Text(s(R.string.monitor_bt_link_scope),style = Body,color = Muted)
                when {
                    busy -> Text(s(R.string.monitor_sampling),style = Body,color = Muted)
                    request != 0 && controllers.isEmpty() ->
                        Text(s(R.string.monitor_bt_controllers_unavailable),style = Body,color = Muted)
                    controllers.isNotEmpty() -> {
                        Text(pluralStringResource(R.plurals.monitor_bt_controller_count,
                            controllers.size,controllers.size),style = Body,color = Ink)
                        for ((id,count) in controllers) Text(
                            "$id · " + if (count == null) s(R.string.monitor_bt_links_unavailable)
                            else pluralStringResource(R.plurals.monitor_bt_link_count,count,count),
                            style = Body,color = if (count == null) Muted else Blue,
                        )
                    }
                }
                TextButton(onClick = {
                    if (active && owns() && !busy) {
                        controllers = emptyList()
                        busy = true
                        request++
                    }
                },enabled = active && !busy) {
                    Text(s(if (request == 0) R.string.monitor_bt_read_links else R.string.monitor_bt_refresh_links))
                }
            }
        }
    }
}

@Composable
internal fun BluetoothUnmeasured() {
    InfoBanner(Tone.Quiet,s(R.string.monitor_bt_not_reported),s(R.string.monitor_bt_unmeasured),R.drawable.ic_info)
}
