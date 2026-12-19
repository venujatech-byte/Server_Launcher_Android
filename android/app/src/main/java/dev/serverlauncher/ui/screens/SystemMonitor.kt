package dev.serverlauncher.ui.screens

import android.text.format.DateFormat
import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*
import java.util.Date
import kotlinx.coroutines.*
import uniffi.server_launcher_core.PanelRow
import uniffi.server_launcher_core.RemoteException
import uniffi.server_launcher_core.Session

@Composable
fun SystemMonitor(a: Actions, name: String) {
    val entry = LocalLifecycleOwner.current
    val lifecycle = entry.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val view = LocalView.current
    val nav = LocalPickerNavigation.current
    val latest by rememberUpdatedState(a)
    val vault by VaultLease.owners.state.collectAsState()
    var focused by remember(view,lifecycle) { mutableStateOf(view.hasWindowFocus()) }
    var foreground by remember(view,lifecycle) { mutableIntStateOf(0) }
    DisposableEffect(view,lifecycle) {
        val tree = view.viewTreeObserver
        val focus = ViewTreeObserver.OnWindowFocusChangeListener {
            focused = it
            if (!it) foreground++
        }
        val observer = LifecycleEventObserver { _,event ->
            if (event == Lifecycle.Event.ON_PAUSE) foreground++
        }
        tree.addOnWindowFocusChangeListener(focus)
        lifecycle.addObserver(observer)
        focused = view.hasWindowFocus()
        onDispose {
            foreground++
            if (tree.isAlive) tree.removeOnWindowFocusChangeListener(focus)
            lifecycle.removeObserver(observer)
        }
    }
    // Readings, history and live permission belong to one focused visit, not saved state.
    if (a.covered || lifecycleState != Lifecycle.State.RESUMED) return
    val local = a.deviceWorkspace
    val connection = a.connection
    val session = a.verifiedSession?.takeIf { connection?.host?.config?.id == a.workspace }
    val config = remember(connection,session) { connection?.host?.config?.copy() }
    val ticket = vault.id
    val target = if (local) s(R.string.monitor_phone) else s(R.string.workspace_ssh,name)
    if (a.preview || !local && (session == null || !VaultLease.current(ticket))) {
        ScreenScaffold(s(R.string.sensors), target, a.back) {
            if (local) InfoBanner(Tone.Info, s(R.string.monitor_scope), s(R.string.monitor_phone_hint))
            else Rows {
                ListRow(R.drawable.ic_shield, s(R.string.monitor_connect), s(R.string.monitor_secure),
                    Tone.Warn, { a.go(Page.Overview) })
            }
        }
        return
    }
    val visit = foreground
    fun ownsVisit() = foreground == visit && focused && view.isAttachedToWindow && view.hasWindowFocus() &&
        lifecycle.currentState == Lifecycle.State.RESUMED && !latest.covered && !latest.preview &&
        latest.workspace == a.workspace && latest.connection === connection &&
        (nav == null || entry is NavBackStackEntry && nav.currentBackStackEntry === entry) &&
        (local || session != null && config == connection?.host?.config &&
            VaultLease.current(ticket) && latest.verifiedSession === session)
    key(a.workspace,session,ticket) {
        var page by remember { mutableStateOf(MonitorPage.Sensors) }
        var process by remember { mutableStateOf<ProcessSelection?>(null) }
        val filters = remember { MonitorFilters() }
        fun back() {
            when {
                process != null -> { page = checkNotNull(process).origin; process = null }
                page == MonitorPage.Disk || page == MonitorPage.WholeDisks -> page = MonitorPage.Storage
                page != MonitorPage.Sensors -> page = MonitorPage.Sensors
                else -> a.back()
            }
        }
        BackHandler(page != MonitorPage.Sensors, ::back)
        val shownPage = page
        val shownProcess = process
        val current = { ownsVisit() && page == shownPage && process === shownProcess }
        if (shownProcess != null && session != null) {
            key(shownProcess) {
                ProcessInspection(a,target,session,shownProcess.pid,shownPage == MonitorPage.Io,
                    active = focused,visit = visit,automatic = visit == shownProcess.visit,
                    current = current,back = ::back)
            }
        } else key(shownPage) {
            val activeFilters = if (shownPage.processList) filters else remember { MonitorFilters() }
            MonitorPanel(a,name,target,local,session,shownPage,activeFilters,::back,
                active = focused,visit = visit,current = current,overview = { a.go(Page.Overview) },
                open = { next ->
                    if (next.processList) {
                        filters.query = ""
                        filters.top = TopMetric.Cpu
                        filters.sort = if (next == MonitorPage.Top) MonitorSort.Cpu else MonitorSort.Pid
                    }
                    page = next
                },inspect = { row,detail ->
                    val pid = row.id
                    if (current() && pid.toIntOrNull()?.let { it > 0 && it.toString() == pid } == true) {
                        process = ProcessSelection(pid,page,visit)
                        page = detail
                    }
                })
        }
    }
}

private data class ProcessSelection(val pid: String,val origin: MonitorPage,val visit: Int)

private class MonitorFilters {
    var query by mutableStateOf("")
    var sort by mutableStateOf(MonitorSort.Cpu)
    var top by mutableStateOf(TopMetric.Cpu)
    var alertsOnly by mutableStateOf(false)
}

internal class MonitorObservation(firstRead: Boolean) {
    var snapshot by mutableStateOf<MonitorSnapshot?>(null)
    var chart by mutableStateOf(MonitorLine(""))
    var temperature by mutableStateOf(TemperatureDetails())
    var traffic by mutableStateOf(NetworkTrafficDetails())
    var power by mutableStateOf(PowerDetails())
    var wifi by mutableStateOf(WifiDetails())
    var disk by mutableStateOf(DiskIoDetails())
    var busy by mutableStateOf(firstRead)
    var updated by mutableStateOf("")
    var seconds by mutableIntStateOf(0)
    var error by mutableIntStateOf(0)
    var revision by mutableIntStateOf(0)
    var requested by mutableStateOf(firstRead)
    var remaining = if (firstRead) 1 else 0
        private set

    fun request(interval: Int = 0, run: Boolean = true) {
        remaining = if (run) monitorSampleLimit(interval) else 0
        restart(interval,run)
    }

    fun refreshNow() {
        if (busy) return
        if (seconds == 0) request()
        // Refresh advances the next read in this round. It neither switches
        // to Manual nor grants a fresh sampling allowance.
        else if (remaining > 0) restart(seconds,true)
    }

    fun beginRead() {
        check(remaining > 0)
        remaining--
        busy = true
    }

    fun finish() {
        busy = false
        seconds = 0
        remaining = 0
        requested = false
    }

    private fun restart(interval: Int,run: Boolean) {
        seconds = interval
        busy = run
        requested = run
        revision++
    }
}

@Composable
internal fun observeMonitor(local: Boolean, session: Session?, page: MonitorPage, pid: String?,
                            active: Boolean, visit: Int, automatic: Boolean = true,
                            current: () -> Boolean): MonitorObservation {
    val state = remember(visit) { MonitorObservation(automatic) }
    val context = LocalContext.current.applicationContext
    val version = state.revision
    val owns by rememberUpdatedState(current)
    LaunchedEffect(state,version,active) {
        if (!active || !state.requested || !owns()) {
            state.busy = false
            return@LaunchedEffect
        }
        state.error = 0
        try {
            collectMonitor(page,state.seconds,read = {
                if (!owns() || version != state.revision) throw CancellationException()
                state.beginRead()
                withContext(Dispatchers.IO) {
                    if (local) readPhoneMonitor(context, page)
                    else readRemoteMonitor(requireNotNull(session), page, pid)
                }
            },publish = { result ->
                if (!owns() || version != state.revision) throw CancellationException()
                state.snapshot = result
                if (page == MonitorPage.Temperature) state.temperature = state.temperature.observe(result.rows)
                else if (page == MonitorPage.Traffic && !local) state.traffic = state.traffic.observe(result.rows)
                else if (page == MonitorPage.Power) state.power = state.power.observe(result.rows,local)
                else if (page == MonitorPage.Wifi) state.wifi = state.wifi.observe(result.rows)
                else if (page == MonitorPage.Disk) state.disk = state.disk.observe(result.rows)
                else if (page != MonitorPage.Sensors || local)
                    state.chart = result.highlights.firstOrNull()?.let(state.chart::append) ?: MonitorLine("")
                state.updated = DateFormat.getTimeFormat(context).format(Date())
                state.busy = false
            },limit = state.remaining)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (version == state.revision && owns()) {
                state.snapshot = null
                state.chart = MonitorLine("")
                state.temperature = state.temperature.unavailable()
                state.traffic = state.traffic.unavailable()
                state.power = state.power.unavailable()
                state.wifi = state.wifi.unavailable()
                state.disk = state.disk.unavailable()
                state.updated = ""
                state.error = when {
                    page.processDetail -> R.string.monitor_process_error
                    page == MonitorPage.WholeDisks && error is RemoteException.Failed ->
                        R.string.monitor_whole_disks_unavailable
                    error is RemoteException -> error.messageId()
                    else -> R.string.monitor_error_hint
                }
            }
        } finally {
            if (version == state.revision) state.finish()
        }
    }
    return state
}

@Composable
private fun MonitorPanel(
    a: Actions, name: String, target: String, local: Boolean, session: Session?, page: MonitorPage,
    filters: MonitorFilters, back: () -> Unit, active: Boolean, visit: Int, current: () -> Boolean, overview: () -> Unit,
    open: (MonitorPage) -> Unit, inspect: (PanelRow, MonitorPage) -> Unit,
) {
    var expanded by remember(visit) { mutableStateOf<PanelRow?>(null) }
    var logicalCpu by remember { mutableStateOf(false) }
    val state = observeMonitor(local,session,page,null,active && !logicalCpu && expanded == null,visit,current = current)
    if (logicalCpu) {
        LogicalCpuUsage(a, target) { logicalCpu = false }
        return
    }
    val selected = expanded
    if (selected != null) {
        MonitorReading(target, selected) { expanded = null }
        return
    }
    val snapshot = state.snapshot
    val rows = snapshot?.rows.orEmpty()
    val query = filters.query
    val sort = filters.sort
    val alerts = filters.alertsOnly
    val thermalPage = page == MonitorPage.Temperature
    val thermal = state.temperature
    val trafficPage = page == MonitorPage.Traffic
    val traffic = state.traffic
    val powerPage = page == MonitorPage.Power
    val power = state.power
    val wifiPage = page == MonitorPage.Wifi
    val wifi = state.wifi
    val storagePage = page == MonitorPage.Storage
    val volumes = snapshot?.storageVolumes.orEmpty()
    val bluetoothPage = page == MonitorPage.Bluetooth
    val radios = remember(bluetoothPage,rows) { if (bluetoothPage) bluetoothRadios(rows) else emptyList() }
    val diskPage = page == MonitorPage.Disk
    val disk = state.disk
    val customDetail = thermalPage || trafficPage || powerPage || wifiPage || storagePage || bluetoothPage || diskPage
    val visible = if (customDetail) emptyList() else key(state,rows,query,sort,alerts) {
        produceState(emptyList<PanelRow>()) {
            value = withContext(Dispatchers.Default) { filterMonitor(page,rows,query,sort,alerts) }
        }.value
    }
    val dashboard = page == MonitorPage.Sensors
    val top = page == MonitorPage.Top
    val metric = filters.top
    var options by remember(visit) { mutableStateOf(false) }
    val hasOptions = page.canPoll()
    BackHandler(enabled = hasOptions && options) { options = false }
    ScreenScaffold(s(page.label), target, back, trailing = {
        Row {
            if (!top) IconButton(onClick = { if (current()) state.refreshNow() },enabled = active && !state.busy) {
                Glyph(R.drawable.ic_refresh_cw,if (state.busy) Dim else Blue,description = s(R.string.refresh))
            }
            if (hasOptions) IconButton({ if (current()) options = !options },enabled = active) {
                Box(Modifier.rotate(90f)) {
                    Glyph(R.drawable.ic_ellipsis,description = s(if (top) R.string.monitor_top_options
                        else R.string.monitor_sensor_options))
                }
            }
        }
    },scroll = false) {
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth(),color = Blue)
        if (hasOptions && options) {
            // Stay in this window: a focusable popup would discard the current samples.
            Card(radius = 16) {
                Column(Modifier.fillMaxWidth().heightIn(max = 192.dp)
                    .verticalScroll(rememberScrollState()).padding(12.dp)) {
                    if (top) TextButton({ if (current() && !state.busy) {
                        options = false
                        state.refreshNow()
                    } },enabled = !state.busy) { Text(s(R.string.refresh)) }
                    val canChoose = !state.busy || state.seconds > 0
                    MonitorRefresh(state.seconds,enabled = canChoose) {
                        if (current() && (!state.busy || state.seconds > 0)) {
                            options = false
                            state.request(it,run = it != 0)
                        }
                    }
                }
            }
            Spacer(Modifier.height(9.dp))
        }
        if (top) {
            TopAppsControls(metric,query,sort,choose = {
                if (filters.top != it) {
                    filters.top = it
                    filters.sort = it.sort
                }
            },search = { filters.query = it },sortByPid = {
                filters.sort = if (sort == MonitorSort.Pid) filters.top.sort else MonitorSort.Pid
            })
        }
        LazyColumn(Modifier.fillMaxSize(),verticalArrangement = Arrangement.spacedBy(9.dp)) {
            if (!dashboard || local) item { MonitorStatus(state.busy,state.updated,state.seconds > 0) }
            if (state.error != 0) item {
                InfoBanner(Tone.Warn, s(R.string.monitor_error), s(state.error), R.drawable.ic_triangle_alert)
                if (!local) SectionHeader(s(R.string.monitor_connect), s(R.string.monitor_overview), overview)
            }
            val readings = state.snapshot?.highlights.orEmpty()
            if (dashboard && !local) item { MonitorOverviewValues(readings) }
            else if (page == MonitorPage.Cpu || page == MonitorPage.Ram) {
                item { MonitorUsageCard(page == MonitorPage.Cpu,readings,state.chart) }
            } else if (thermalPage) item {
                TemperatureHero(thermal,waiting = state.busy && snapshot == null && state.error == 0)
            } else if (trafficPage) item {
                if (local) AppTrafficTotals(rows)
                else NetworkTrafficHero(traffic,waiting = state.busy && snapshot == null && state.error == 0)
            } else if (powerPage) item {
                PowerHero(power,local,waiting = state.busy && snapshot == null && state.error == 0)
            } else if (wifiPage) item {
                WifiHero(wifi,waiting = state.busy && snapshot == null && state.error == 0)
            } else if (storagePage) item {
                val summary = if (local) volumes.firstOrNull() else volumes.firstOrNull { it.mount == "/" }
                StorageHero(summary,local,waiting = state.busy && snapshot == null && state.error == 0)
            } else if (bluetoothPage) item {
                BluetoothRadioSummary(radios,waiting = state.busy && snapshot == null && state.error == 0)
            } else if (diskPage) item {
                DiskIoHero(disk,waiting = state.busy && snapshot == null && state.error == 0)
            } else if (!top && readings.isNotEmpty()) item { MonitorHighlights(readings,state.chart) }
            if (dashboard) {
                item {
                    SectionHeader(s(R.string.monitor_highlights,if (local) target else name))
                    if (!local) MonitorStatus(state.busy,state.updated,state.seconds > 0)
                }
                item { MonitorGrid(local,open) { a.go(Page.Home) } }
                if (local) item { Text(s(R.string.monitor_phone_hint),style = Body,color = Muted) }
                else item {
                    Rows {
                        ListRow(R.drawable.ic_scroll_text,s(R.string.monitor_journal),s(R.string.monitor_host_journal),
                            Tone.Info,{ open(MonitorPage.Journal) })
                    }
                }
            }
            if (!local && page == MonitorPage.Cpu && a.verifiedSession != null) item {
                Rows {
                    ListRow(R.drawable.ic_activity, s(R.string.logical_cpu_title),
                        s(R.string.logical_cpu_open_hint), Tone.Info, {
                            state.request(run = false)
                            logicalCpu = true
                        })
                }
            }
            if (storagePage && !local && (volumes.isNotEmpty() || query.isNotEmpty())) {
                item {
                    SectionHeader(s(R.string.monitor_storage_mounts))
                    SearchField(query,s(R.string.monitor_storage_filter),{ filters.query = it.take(128) })
                }
                val term = query.trim()
                val matching = if (term.isEmpty()) volumes else volumes.filter {
                    it.mount.contains(term,true) || it.source.contains(term,true)
                }
                if (matching.isEmpty()) item { Text(s(R.string.monitor_no_matches),style = Body,color = Muted) }
                items(matching,key = { "mount:" + it.mount }) { volume -> StorageMountCard(volume) }
            }
            if (storagePage && !local) item {
                Rows {
                    ListRow(R.drawable.ic_database, s(R.string.monitor_whole_disks),
                        s(R.string.monitor_whole_disks_hint), Tone.Good, { open(MonitorPage.WholeDisks) })
                    ListRow(R.drawable.ic_database, s(R.string.monitor_disk_io), s(R.string.monitor_host_disk),
                        Tone.Aqua, { open(MonitorPage.Disk) })
                }
            }
            monitorNote(page, local)?.let { note -> item { Text(s(note), color = Muted, style = Body) } }
            if (state.snapshot?.wholeDisksIncomplete == true) item {
                InfoBanner(Tone.Info, s(R.string.monitor_whole_disks), s(R.string.monitor_whole_disks_partial))
            }
            if (thermalPage) {
                if (thermal.readings.isNotEmpty()) item { SectionHeader(s(R.string.monitor_temperature_sensors)) }
                items(thermal.readings,key = { "temperature:" + it.source.id }) { reading ->
                    TemperatureSensorRow(reading,selected = reading.source == thermal.selected,enabled = active) {
                        if (current() && state.temperature === thermal) state.temperature = thermal.select(reading.source)
                    }
                }
                if (thermal.fans.isNotEmpty()) item { SectionHeader(s(R.string.monitor_temperature_fans)) }
                items(thermal.fans,key = { "fan:" + it.source.id }) { reading -> TemperatureFanRow(reading) }
            }
            if (trafficPage && !local && traffic.interfaces.isNotEmpty()) {
                item { SectionHeader(s(R.string.monitor_traffic_interfaces)) }
                items(traffic.interfaces,key = { "interface:" + it.name }) { value ->
                    NetworkInterfaceRow(value,selected = value.name == traffic.selectedName,enabled = active) {
                        if (current() && state.traffic === traffic) state.traffic = traffic.select(value.name)
                    }
                }
            }
            if (powerPage && !local && (power.supplies.size > 1 || power.selected == null) && power.supplies.isNotEmpty()) {
                item { SectionHeader(s(R.string.monitor_power_supplies)) }
                items(power.supplies,key = { "supply:" + it.name }) { value ->
                    PowerSupplyRow(value,selected = value.name == power.selectedName,enabled = active) {
                        if (current() && state.power === power) state.power = power.select(value.name)
                    }
                }
            }
            if (bluetoothPage) {
                if (radios.isNotEmpty()) item { SectionHeader(s(R.string.monitor_bt_switches)) }
                items(radios,key = { "radio:" + it.id }) { radio -> BluetoothRadioCard(radio) }
                if (!local && session != null) item {
                    BluetoothControllerDetails(session,visit,active,current)
                }
                item { BluetoothUnmeasured() }
            }
            if (wifiPage && (wifi.interfaces.size > 1 || wifi.selected == null) && wifi.interfaces.isNotEmpty()) {
                item { SectionHeader(s(R.string.monitor_wifi_interfaces)) }
                items(wifi.interfaces,key = { "wireless:" + it.name }) { reading ->
                    WifiInterfaceRow(reading,selected = reading.name == wifi.selectedName,enabled = active) {
                        if (current() && state.wifi === wifi) state.wifi = wifi.select(reading.name)
                    }
                }
            }
            if (diskPage && (disk.devices.size > 1 || disk.selected == null) && disk.devices.isNotEmpty()) {
                item { SectionHeader(s(R.string.monitor_disk_devices)) }
                items(disk.devices,key = { it.device.name }) { reading ->
                    DiskIoDeviceRow(reading.device,selected = reading.device == disk.selectedDevice,enabled = active) {
                        if (current() && state.disk === disk) state.disk = disk.select(reading.device)
                    }
                }
            }
            if (!customDetail && state.snapshot != null && rows.isEmpty() && readings.isEmpty()) item {
                val detail = if (page == MonitorPage.WholeDisks) R.string.monitor_whole_disks_empty else R.string.monitor_no_data
                InfoBanner(Tone.Quiet, s(R.string.monitor_empty), s(detail), R.drawable.ic_info)
            }
            if (!customDetail && rows.isNotEmpty()) {
                if (!top && (page.processList || page == MonitorPage.Journal)) item {
                    if (page.processList) SegmentedTabs(
                        listOf(s(R.string.monitor_cpu), s(R.string.memory), s(R.string.monitor_pid)),
                        filters.sort.ordinal,
                    ) { filters.sort = MonitorSort.entries[it] }
                    else SegmentedTabs(listOf(s(R.string.monitor_all), s(R.string.monitor_alerts)),
                        if (alerts) 1 else 0) { filters.alertsOnly = it == 1 }
                }
                item {
                    if (!top) SearchField(query,s(if (page.processList) R.string.monitor_find_process else R.string.monitor_filter),
                        { filters.query = it.take(128) })
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp),horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(s(if (top) R.string.monitor_top_active else page.label),style = Section,color = Ink,modifier = Modifier.weight(1f))
                        Text(s(R.string.monitor_count, visible.size, rows.size), style = Body, color = Muted)
                    }
                }
                if (visible.isEmpty()) item { Text(s(R.string.monitor_no_matches), style = Body, color = Muted) }
                items(visible) { row ->
                    if (top) TopAppRow(row,metric,active) {
                        if (current() && state.snapshot === snapshot && filters.top == metric &&
                            filters.query == query && filters.sort == sort) {
                            inspect(row,if (metric == TopMetric.Disk) MonitorPage.Io else MonitorPage.Process)
                        }
                    } else MonitorRow(row) {
                        if (current()) {
                            if (page.processList) {
                                if (state.snapshot === snapshot) inspect(row,MonitorPage.Process)
                            } else {
                                state.request(run = false)
                                expanded = row
                            }
                        }
                    }
                }
            }
        }
    }
}
