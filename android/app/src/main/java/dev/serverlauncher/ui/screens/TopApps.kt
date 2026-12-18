package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.MonitorSort
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.PanelRow

internal enum class TopMetric(val label: Int,val sort: MonitorSort) {
    Cpu(R.string.monitor_cpu,MonitorSort.Cpu),
    Memory(R.string.memory,MonitorSort.Memory),
    Disk(R.string.monitor_top_disk,MonitorSort.Pid),
}

@Composable
internal fun TopAppsControls(metric: TopMetric, query: String, sort: MonitorSort,
                             choose: (TopMetric) -> Unit, search: (String) -> Unit, sortByPid: () -> Unit) {
    val tabs = TopMetric.entries
    SegmentedTabs(tabs.map { s(it.label) },metric.ordinal) { choose(tabs[it]) }
    Spacer(Modifier.height(8.dp))
    SearchField(query,s(R.string.monitor_find_process),{ search(it.take(128)) }) {
        if (metric != TopMetric.Disk) IconButton(sortByPid) {
            Glyph(R.drawable.ic_sliders_horizontal,description = s(if (sort == MonitorSort.Pid)
                R.string.monitor_top_sort_usage else R.string.monitor_top_sort_pid))
        }
    }
    if (metric == TopMetric.Disk)
        Text(s(R.string.monitor_top_disk_hint),Modifier.padding(vertical = 6.dp),style = Small,color = Muted)
}

/** Only the existing measured CPU/memory columns. Linux does not provide a top-per-process disk rank here. */
@Composable
internal fun TopAppRow(row: PanelRow, metric: TopMetric, enabled: Boolean, inspect: () -> Unit) {
    val value = when (metric) {
        TopMetric.Cpu -> row.state.removeSuffix(" CPU")
        TopMetric.Memory -> row.detail.substringAfter(" · ","").substringBefore(" memory · ","")
        TopMetric.Disk -> ""
    }
    val usage = value.takeIf {
        it.endsWith('%') && it.dropLast(1).toDoubleOrNull()?.let { number -> number.isFinite() && number >= 0.0 } == true
    }
    Card(radius = 16) {
        ListRow(R.drawable.ic_box,row.title,row.subtitle,Tone.Info,
            onClick = inspect.takeIf { enabled },wrapTitle = true) {
            if (metric == TopMetric.Disk) Glyph(R.drawable.ic_chevron_right,Dim,17)
            else Text(usage ?: s(R.string.monitor_metric_unavailable),style = Label,color = Blue)
        }
    }
}
