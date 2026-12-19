package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.ContainerIo
import dev.serverlauncher.data.ContainerOverviewUsage
import dev.serverlauncher.data.EngineLocation
import dev.serverlauncher.data.reportedContainerPercent
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.SectionHeader
import dev.serverlauncher.ui.kit.Sparkline
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import uniffi.server_launcher_core.PanelRow
import uniffi.server_launcher_core.Session

private const val RECENT_READS = 24
private fun percentage(text: String?): Float? =
    reportedContainerPercent(text)?.dropLast(1)?.toFloatOrNull()

internal data class ContainerUsage(val cpu: Float?, val memory: Float?)

/** Take note of actual successful reads. A missing percentage is a gap, never a zero. */
internal class ContainerTrend {
    private val entries = mutableStateListOf<ContainerUsage>()
    val samples: List<ContainerUsage> get() = entries.toList()
    var revision = 0L
        private set

    fun record(ticket: Long, rows: List<PanelRow>) {
        if (ticket != revision) return
        if (entries.size == RECENT_READS) entries.removeAt(0)
        entries.add(ContainerUsage(percentage(rows.firstOrNull { it.id == "CPUPerc" }?.subtitle),
            percentage(rows.firstOrNull { it.id == "MemPerc" }?.subtitle)))
    }

    fun invalidate(ticket: Long) { if (ticket == revision) clear() }

    fun clear() { revision++; entries.clear() }
}

internal fun List<ContainerUsage>.recent(metric: (ContainerUsage) -> Float?): List<Float> =
    takeLastWhile { metric(it) != null }.mapNotNull(metric)

internal data class ContainerStatsFeed(val status: RemoteRead<List<PanelRow>>, val trend: ContainerTrend?)

/** Wrap the existing reader, not its scheduling. Equal replies are separate observations. */
@Composable
internal fun containerStats(
    a: Actions, target: EngineLocation, owner: Session?, refresh: Int, follow: Boolean
): ContainerStatsFeed {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val trend = if (follow && owner != null && !a.covered && !a.preview)
        remember(a.workspace,target.id,owner,lifecycle) { ContainerTrend() } else null
    if (trend != null) {
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { trend.clear() }
        DisposableEffect(trend) { onDispose { trend.clear() } }
    }
    val current by rememberUpdatedState(trend)
    val route by rememberUpdatedState(a)
    val status = remoteRead(a,target,refresh,follow,minimumState = Lifecycle.State.RESUMED) { session ->
        fun ownsRead() = !route.preview && !route.covered && session === owner &&
            route.verifiedSession === session && lifecycle.currentState == Lifecycle.State.RESUMED
        if (!ownsRead()) throw CancellationException()
        val start = current
        val ticket = start?.revision
        val rows = try {
            target.read(session)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Following does not bridge a failed measurement to the next explicit Refresh.
            currentCoroutineContext().ensureActive()
            if (ticket != null && current === start && ownsRead()) start?.invalidate(ticket)
            throw failure
        }
        currentCoroutineContext().ensureActive()
        if (!ownsRead()) throw CancellationException()
        if (ticket != null && current === start) start?.record(ticket, rows)
        rows
    }
    return ContainerStatsFeed(status,trend)
}

@Composable
internal fun ContainerOverviewUsageCard(status: RemoteRead<List<PanelRow>>?) {
    val rows = status?.value
    val reading = remember(rows) { rows?.let(ContainerOverviewUsage::from) }
    Card {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHeader(s(R.string.engine_overview_usage))
            when {
                status == null -> Text(s(R.string.engine_overview_usage_not_running), style = Body, color = Muted)
                status.error != 0 || reading != null && reading.cpu == null && reading.memory == null ->
                    Text(s(R.string.engine_stats_unavailable), style = Body, color = Muted)
                reading == null -> Text(s(R.string.engine_overview_usage_reading), style = Body, color = Muted)
                else -> {
                    val unavailable = s(R.string.engine_overview_usage_field_missing)
                    IoRow(s(R.string.cpu), reading.cpu ?: unavailable)
                    IoRow(s(R.string.memory), reading.memory?.let { s(R.string.engine_overview_memory_amount, it.first, it.second) }
                        ?: unavailable)
                    Text(s(R.string.engine_overview_usage_snapshot), style = Small, color = Muted)
                }
            }
        }
    }
}

@Composable
internal fun ContainerIoCard(io: ContainerIo) {
    Card {
        Column(Modifier.padding(14.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHeader(s(R.string.engine_transfer_totals))
            if (io.network == null) {
                Text(s(R.string.engine_network_totals_missing), style = Body, color = Muted)
            } else {
                IoRow(s(R.string.engine_network_in), io.network.first)
                IoRow(s(R.string.engine_network_out), io.network.second)
            }
            if (io.block == null) {
                Text(s(R.string.engine_block_totals_missing), style = Body, color = Muted)
            } else {
                IoRow(s(R.string.engine_block_read), io.block.first)
                IoRow(s(R.string.engine_block_written), io.block.second)
            }
        }
    }
}

@Composable
private fun IoRow(name: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Text(name, Modifier.weight(1f), style = Body, color = Dim)
        Text(value, style = Label, color = Ink)
    }
}

@Composable
internal fun ContainerTrendCard(trend: ContainerTrend) {
    val samples = trend.samples
    val cpu = remember(samples) { samples.recent(ContainerUsage::cpu) }
    val memory = remember(samples) { samples.recent(ContainerUsage::memory) }
    Card {
        Column(Modifier.padding(14.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHeader(s(R.string.engine_recent_usage))
            if (samples.isEmpty()) Text(s(R.string.engine_trend_wait),style = Body,color = Muted)
            else {
                StatSeries(s(R.string.engine_trend_cpu),cpu,Blue)
                StatSeries(s(R.string.engine_trend_memory),memory,Green)
                Text(s(R.string.engine_trend_note),style = Small,color = Muted)
            }
        }
    }
}

@Composable
private fun StatSeries(label: String, values: List<Float>, color: Color) {
    Text(label,style = Label,color = Ink)
    val latest = values.lastOrNull()
    Text(if (latest == null) s(R.string.engine_trend_missing) else s(R.string.engine_trend_values,
        latest,checkNotNull(values.minOrNull()),checkNotNull(values.maxOrNull()),values.size),
        style = Body,color = Muted)
    if (values.size >= 2) Sparkline(values,color,false)
}
