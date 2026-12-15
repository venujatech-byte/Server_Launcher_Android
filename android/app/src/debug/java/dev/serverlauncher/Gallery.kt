package dev.serverlauncher

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*

@Composable
fun Gallery(status: Int) = LauncherTheme {
    val activity = LocalActivity.current
    var text by remember { mutableStateOf("") }
    var selected by remember { mutableIntStateOf(1) }
    var check by remember { mutableStateOf(true) }
    val atlas = s(R.string.atlas)
    ScreenScaffold(s(R.string.gallery), s(status), { activity?.finish() }, actions = {
        BottomActions(s(R.string.save), { text = atlas }, s(R.string.cancel), { text = "" }, icon = R.drawable.ic_check)
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            SearchField(text, s(R.string.search_workspaces), { text = it })
            Card { ListRow(R.drawable.ic_server, atlas, s(R.string.host_detail), large = true) {
                StatusChip(s(R.string.online), Tone.Good)
            } }
            Column {
                SectionHeader(s(R.string.quick_access))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    QuickTile(R.drawable.ic_terminal, s(R.string.terminal), Blue, Modifier.weight(1f)) { selected = 0 }
                    QuickTile(R.drawable.ic_folder, s(R.string.files), Orange, Modifier.weight(1f)) { selected = 1 }
                    QuickTile(R.drawable.ic_monitor, s(R.string.desktop), Purple, Modifier.weight(1f)) { selected = 2 }
                }
            }
            SegmentedTabs(stringArrayResource(R.array.runtime).toList(), selected) { selected = it }
            Rows { ToggleRow(R.drawable.ic_shield, s(R.string.check_host), s(R.string.reject), check) { check = it } }
            InfoBanner(Tone.Warn, s(R.string.verify), s(R.string.verify_body), R.drawable.ic_triangle_alert)
            Card { FieldRow(s(R.string.host), text, last = true, onValue = { text = it }) }
            Stepper(stringArrayResource(R.array.steps).toList(), selected)
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                StatTile(s(R.string.latency), s(R.string.timing), Modifier.weight(1f), Green)
                Box(Modifier.weight(2f)) { Sparkline(listOf(1f, 5f, 3f, 7f, 2f, 4f), Blue) }
            }
            KeyValueCard(s(R.string.host) to atlas)
            val sample = "SHA256:bbXpuKG6zhzdmnxq256TlqzFBzRl2f6OOg722cYNbU8"
            MonoBlock(s(R.string.sample), listOf(sample)) {
                activity?.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(null, sample))
            }
        }
    }
}
