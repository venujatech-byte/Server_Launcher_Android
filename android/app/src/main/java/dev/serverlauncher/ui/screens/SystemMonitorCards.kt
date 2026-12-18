package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.PanelRow

@Composable
internal fun MonitorStatus(busy: Boolean, updated: String, live: Boolean) {
    Row(Modifier.fillMaxWidth().heightIn(min = 36.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Text(if (busy) s(R.string.monitor_sampling) else if (updated.isNotEmpty())
            s(R.string.monitor_sample, updated) else s(R.string.monitor_paused),
            Modifier.weight(1f), style = Body, color = Muted)
        StatusChip(s(if (live) R.string.monitor_active else R.string.monitor_manual),
            if (live) Tone.Good else Tone.Quiet, dot = live)
    }
}

@Composable
internal fun MonitorOverviewValues(readings: List<PanelRow>) {
    val cards = listOf("cpu" to R.string.monitor_cpu,"ram" to R.string.memory,"temp" to R.string.monitor_highest_sensor)
    Grid(cards,96) { (key,label),cell ->
        val reading = readings.firstOrNull { it.id == key }
        val tint = when (key) {
            "ram" -> Green
            "temp" -> Orange
            else -> Blue
        }
        val value = reading?.subtitle?.takeUnless { it.isBlank() }
        Card(cell,radius = 18) {
            Column(Modifier.heightIn(min = 82.dp).padding(horizontal = 10.dp,vertical = 12.dp),
                verticalArrangement = Arrangement.SpaceBetween) {
                Text(s(label),style = Body,color = Muted)
                Text(value ?: s(R.string.monitor_metric_unavailable),style = if (value == null) Body else type(22,700),
                    color = if (value == null) Muted else tint)
            }
        }
    }
}

@Composable
internal fun MonitorHighlights(readings: List<PanelRow>, chart: MonitorLine) {
    Grid(readings, 108) { reading, cell ->
        val tint = when (reading.id) {
            "ram" -> Purple
            "power" -> Green
            "temp" -> Orange
            else -> Blue
        }
        Card(cell, radius = 18) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(reading.title, style = Body, color = Muted)
                Text(reading.subtitle, style = if (readings.size > 1) type(18, 700) else Title, color = tint)
                if (reading.detail.isNotBlank() && readings.size == 1) {
                    Text(reading.detail, style = Body, color = Muted)
                }
            }
        }
    }
    if (chart.points.size >= 2) {
        val first = readings.first()
        Card {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(first.title, Modifier.weight(1f), style = Label, color = Ink)
                    Text(s(R.string.monitor_history, chart.points.size), style = Body, color = Dim)
                }
                val minimum = minOf(0f, chart.points.minOrNull() ?: 0f)
                Sparkline(chart.points.map { it - minimum }, Blue)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(chart.points.first().toString(), style = Small, color = Muted)
                    Text(first.subtitle, style = Small, color = Blue)
                }
            }
        }
    }
}

/** A sample sequence, not a time window. Only real bounded CPU or RAM percentages can draw it. */
@Composable
internal fun MonitorUsageCard(cpu: Boolean,readings: List<PanelRow>,chart: MonitorLine) {
    val id = if (cpu) "cpu" else "ram"
    val sample = readings.firstOrNull { it.id == id }
    val use = sample?.usagePercent()
    val current = sample.takeIf { use != null }
    val points = chart.points.takeIf { chart.key == id && use != null && it.lastOrNull() == use }.orEmpty()
    val tint = if (cpu) Blue else Green
    Card {
        Column(Modifier.padding(15.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(s(if (cpu) R.string.monitor_processor_usage else R.string.monitor_memory_usage),style = Label,color = Ink)
            Text(current?.subtitle ?: s(R.string.monitor_metric_unavailable),
                style = if (current != null) Title else Body,color = if (current != null) tint else Muted)
            current?.detail?.takeIf { it.isNotBlank() }?.let { Text(it,style = Body,color = Muted) }
            if (points.size >= 2) {
                Sparkline(points,tint,ceiling = 100f)
                Text(s(R.string.monitor_usage_samples,points.size),style = Body,color = Muted)
            }
        }
    }
}

@Composable
private fun <T> Grid(values: List<T>, minimum: Int, tile: @Composable (T, Modifier) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cell = (minimum * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp
        val count = (maxWidth / cell).toInt().coerceIn(1, minOf(values.size, 3))
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            values.chunked(count).forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    group.forEach { tile(it, Modifier.weight(1f)) }
                    repeat(count - group.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

private val hostMonitorTiles: List<MonitorPage?> = MonitorPage.hostPages.filterNot { it == MonitorPage.Journal } + null

@Composable
internal fun MonitorGrid(local: Boolean, open: (MonitorPage) -> Unit, overview: () -> Unit) {
    val pages = if (local) MonitorPage.phonePages else hostMonitorTiles
    Grid(pages, 110) { page, cell ->
        val (icon, tone) = when (page) {
            MonitorPage.Top -> R.drawable.ic_chart_line to Tone.Good
            MonitorPage.Cpu -> R.drawable.ic_activity to Tone.Info
            MonitorPage.Ram -> R.drawable.ic_server to Tone.Violet
            MonitorPage.Graphics -> R.drawable.ic_monitor to Tone.Aqua
            MonitorPage.Storage -> R.drawable.ic_database to Tone.Warn
            MonitorPage.Wifi -> R.drawable.ic_network to Tone.Info
            MonitorPage.Traffic -> R.drawable.ic_arrow_right_left to Tone.Good
            MonitorPage.Power -> R.drawable.ic_power to Tone.Good
            MonitorPage.Bluetooth -> R.drawable.ic_link to Tone.Info
            MonitorPage.Temperature -> R.drawable.ic_chart_line to Tone.Warn
            MonitorPage.Processes -> R.drawable.ic_list_tree to Tone.Violet
            null -> R.drawable.ic_activity to Tone.Aqua
            else -> R.drawable.ic_scroll_text to Tone.Aqua
        }
        QuickTile(icon,s(page?.label ?: R.string.monitor_overview),tone.fg,cell) {
            if (page == null) overview() else open(page)
        }
    }
}

@Composable
internal fun MonitorRefresh(seconds: Int, disclosure: Boolean = false, enabled: Boolean = true, choose: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    if (disclosure) Rows {
        ListRow(R.drawable.ic_refresh_cw,s(R.string.monitor_interval),
            if (seconds == 0) s(R.string.monitor_manual) else s(R.string.monitor_every,seconds),
            Tone.Info,{ expanded = !expanded }) {
            Glyph(if (expanded) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right,Dim)
        }
    }
    if (disclosure && !expanded) return
    Column(Modifier.fillMaxWidth(),verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!disclosure) SectionHeader(s(R.string.monitor_interval))
        SegmentedTabs(monitorIntervals.map {
            if (it == 0) s(R.string.monitor_manual) else s(R.string.monitor_every, it)
        },monitorIntervals.indexOf(seconds),if (!enabled) null else { index ->
            val selected = monitorIntervals[index]
            if (disclosure) expanded = false
            if (selected != seconds) choose(selected)
        })
        Text(s(R.string.monitor_wait, MAX_MONITOR_SAMPLES), style = Body, color = Dim)
    }
}

@Composable
internal fun MonitorRow(row: PanelRow, click: () -> Unit) {
    Card(radius = 16) {
        Row(Modifier.fillMaxWidth().tap(click).heightIn(min = 60.dp).padding(14.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(5.dp)) {
                // Layout just the preview here. Very long unbroken journal messages
                // are rendered separately in bounded pieces in MonitorReading.
                Text(row.title.take(512), style = Label, color = Ink, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                if (row.subtitle.isNotBlank()) Text(row.subtitle.take(512), style = Body,
                    color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (row.detail.isNotBlank()) Text(row.detail.take(512), style = Body,
                    color = Dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (row.state.isNotBlank()) {
                val tone = when (row.state) {
                    "Error" -> Tone.Danger
                    "Warning" -> Tone.Warn
                    "Debug" -> Tone.Quiet
                    else -> Tone.Info
                }
                Box(Modifier.widthIn(max = 108.dp)) { StatusChip(row.state, tone, false) }
            }
            Glyph(R.drawable.ic_chevron_right, Dim, 16)
        }
    }
}

@Composable
internal fun MonitorReading(target: String, row: PanelRow, close: () -> Unit) {
    BackHandler(onBack = close)
    val blocks = remember(row) {
        listOf(row.subtitle, row.state, row.detail, row.title).filter { it.isNotEmpty() }
            .map(::outputChunks)
    }
    ScreenScaffold(s(R.string.monitor_details), target, close, scroll = false) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            blocks.forEach { chunks ->
                items(chunks) { text ->
                    Card(color = Inset, radius = 14) {
                        SelectionContainer { Text(text, Modifier.padding(14.dp), style = Mono, color = Ink) }
                    }
                }
            }
        }
    }
}

internal fun monitorNote(page: MonitorPage, local: Boolean): Int? = if (local) when (page) {
    MonitorPage.Cpu -> R.string.monitor_local_cpu
    MonitorPage.Storage -> R.string.monitor_local_storage
    MonitorPage.Traffic -> R.string.monitor_local_data
    MonitorPage.Temperature -> R.string.monitor_local_temp
    else -> null
} else when (page) {
    MonitorPage.Graphics -> R.string.monitor_host_gpu
    MonitorPage.Bluetooth -> R.string.monitor_host_bt
    MonitorPage.Wifi -> R.string.monitor_host_wifi
    MonitorPage.Traffic -> R.string.monitor_host_data
    MonitorPage.Disk -> R.string.monitor_host_disk
    MonitorPage.WholeDisks -> R.string.monitor_whole_disks_hint
    MonitorPage.Top, MonitorPage.Processes -> R.string.monitor_host_processes
    MonitorPage.Descriptors -> R.string.monitor_host_files
    MonitorPage.Maps -> R.string.monitor_host_maps
    MonitorPage.Io -> R.string.monitor_host_io
    MonitorPage.Journal -> R.string.monitor_host_journal
    else -> null
}
