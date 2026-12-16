package dev.serverlauncher.ui.nav

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import uniffi.server_launcher_core.*
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.screens.verifiedSession
import dev.serverlauncher.ui.theme.*

private data class Probe(val at: Long, val key: HostKey?)

@Composable
fun Workspaces(open: Boolean, hosts: List<Host>, active: String?, linked: Boolean, devices: List<Pair<String,String>>, openDevice: () -> Unit, close: () -> Unit,
               add: () -> Unit, choose: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val filtered by remember(hosts) { derivedStateOf {
        hosts.filter { it.name.contains(query,true) || it.os.contains(query,true) }
    } }
    val cache = remember { mutableStateMapOf<HostConfig, Probe>() }
    val limit = remember { Semaphore(4) }
    val state = rememberLazyListState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    ScreenScaffold(s(R.string.workspaces), s(R.string.choose), close, scroll = false, trailing = {
        IconButton(add) { Glyph(R.drawable.ic_plus, description = s(R.string.add_host)) }
    }) {
        LazyColumn(state = state) {
            item("local") {
                SearchField(query, s(R.string.search_workspaces), { query = it }) {
                    IconButton(add) { Glyph(R.drawable.ic_plus, description = s(R.string.add_host)) }
                }
                Spacer(Modifier.height(18.dp))
                SectionHeader(s(R.string.device))
                Rows {
                    if (s(R.string.phone).contains(query,true))
                        ListRow(R.drawable.ic_smartphone, s(R.string.phone), s(R.string.space), onClick = { choose("phone") })
                    if (s(R.string.termux).contains(query,true))
                        ListRow(R.drawable.ic_terminal, s(R.string.termux), s(if (linked) R.string.linked_detail else R.string.optional),
                            Tone.Violet, { choose("termux") })
                }
                Spacer(Modifier.height(18.dp))
                SectionHeader(s(R.string.hosts), s(R.string.add_host), add)
            }
            itemsIndexed(filtered, key = { _, host -> host.id }) { index, host ->
                val config = host.config
                val visible by remember(host.id) { derivedStateOf {
                    state.layoutInfo.visibleItemsInfo.any { it.key == host.id }
                } }
                LaunchedEffect(config, visible, open, lifecycle, host.online, host.info?.fingerprint) {
                    if (!open || !visible || config == null || host.online) return@LaunchedEffect
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        limit.withPermit {
                            val cached = cache[config]
                            if (cached != null && SystemClock.elapsedRealtime() - cached.at < 30_000 &&
                                (cached.key == null || cached.key.previous.orEmpty() == host.info?.fingerprint.orEmpty())) return@withPermit
                            try {
                                val key = inspectHost(config)?.use { it.keyInfo() }
                                cache[config] = Probe(SystemClock.elapsedRealtime(), key)
                            } catch (_: VaultException) { cache.remove(config) }
                        }
                    }
                }
                val probe = if (config == null || host.online) null else cache[config]
                val key = probe?.key
                val changed = key?.previous != null && key.previous != key.fingerprint
                val online = host.online || key != null && !changed
                val tone = if (changed) Tone.Danger else if (online) Tone.Good else Tone.Quiet
                val detail = when {
                    changed -> s(R.string.key_changed)
                    key != null -> s(R.string.latency_ms,key.latencyMs.toLong())
                    else -> host.detail
                }
                val top = if (index == 0) 24.dp else 0.dp
                val bottom = if (index == filtered.lastIndex) 24.dp else 0.dp
                Box(Modifier.clip(RoundedCornerShape(top,top,bottom,bottom)).background(SurfaceColor)
                    .padding(top = top / 6, bottom = bottom / 6)) {
                    ListRow(if (online) R.drawable.ic_server else R.drawable.ic_monitor, host.name,
                        if (detail == "–") host.os else host.os + "  ·  " + detail, tone, { choose(host.id) }) {
                        when {
                            changed -> Glyph(R.drawable.ic_triangle_alert,Red)
                            host.id == active -> Glyph(R.drawable.ic_check, Green)
                            probe != null -> StatusChip(s(if (online) R.string.online else R.string.offline),tone)
                            else -> HostStatus(host)
                        }
                    }
                }
            }
            item("devices") {
                val matches = devices.filter { it.first.contains(query,true) }
                if (matches.isNotEmpty()) {
                    Spacer(Modifier.height(18.dp))
                    SectionHeader(s(R.string.connected_devices))
                    Rows {
                        for ((name,detail) in matches)
                            ListRow(R.drawable.ic_smartphone, name, detail, onClick = openDevice)
                    }
                }
            }
        }
    }
}

/** A live SFTP-only session can be authenticated without supporting shell metrics. */
@Composable
internal fun Actions.displayHost(saved: Host?): Host? {
    if (saved == null || connection?.host != saved || verifiedSession == null) return saved
    val stats = connection.stats
    val uptime = stats?.seconds?.toLong()?.let {
        if (it >= 86400) s(R.string.uptime_days, it / 86400, it / 3600 % 24)
        else s(R.string.uptime_hours, it / 3600, it / 60 % 60)
    }
    return saved.copy(online = true, os = stats?.os ?: saved.os,
        detail = stats?.let { s(R.string.latency_ms,it.latencyMs.toLong()) } ?: "–",
        info = saved.info?.copy(uptime = uptime ?: "–", services = stats?.services?.toString() ?: "–",
            verified = true))
}

@Composable
fun HostStatus(host: Host) {
    val label = when {
        host.online -> R.string.online
        host.config != null -> R.string.not_checked
        else -> R.string.offline
    }
    StatusChip(s(label), if (host.online) Tone.Good else Tone.Quiet)
}
