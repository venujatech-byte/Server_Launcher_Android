package dev.serverlauncher.ui.screens

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.compose.currentBackStackEntryAsState
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private fun ActivityKind.label() = when (this) {
    ActivityKind.Workspace -> R.string.workspaces
    ActivityKind.Host -> R.string.hosts
    ActivityKind.Connection -> R.string.activity_connection
    ActivityKind.Project -> R.string.servers
    ActivityKind.Console -> R.string.terminal
    ActivityKind.Command -> R.string.command
    ActivityKind.Script -> R.string.scripts
    ActivityKind.Service -> R.string.services
    ActivityKind.Transfer -> R.string.activity_transfer
    ActivityKind.Docker -> R.string.docker
    ActivityKind.Desktop -> R.string.desktop
    ActivityKind.Device -> R.string.devices
    ActivityKind.Backup -> R.string.activity_backup
    ActivityKind.Security -> R.string.activity_security
    ActivityKind.Settings -> R.string.settings
    ActivityKind.Http -> R.string.http
    ActivityKind.Package -> R.string.apps
    ActivityKind.Runtime -> R.string.runtime_title
}

private val activityResultFilters: List<Pair<ActivityResultCode?, Int>> = listOf(
    null to R.string.activity_all,
    ActivityResultCode.Warning to R.string.activity_warnings,
    ActivityResultCode.Failed to R.string.activity_errors,
    ActivityResultCode.Success to R.string.activity_success,
    ActivityResultCode.Started to R.string.activity_started,
    ActivityResultCode.Cancelled to R.string.activity_cancelled,
)

private fun ActivityResultCode.presentation() = when (this) {
    ActivityResultCode.Started -> Triple(R.string.activity_started, R.drawable.ic_play, Tone.Info)
    ActivityResultCode.Success -> Triple(R.string.activity_success, R.drawable.ic_circle_check, Tone.Good)
    ActivityResultCode.Cancelled -> Triple(R.string.activity_cancelled, R.drawable.ic_x, Tone.Quiet)
    ActivityResultCode.Warning -> Triple(R.string.activity_warning, R.drawable.ic_triangle_alert, Tone.Warn)
    ActivityResultCode.Failed -> Triple(R.string.activity_failed, R.drawable.ic_triangle_alert, Tone.Danger)
}

@Composable
private fun LogScreen(a: Actions, name: String, title: String, back: () -> Unit, content: @Composable (Journal, Boolean) -> Unit) {
    val state by ActivityLog.state.collectAsState()
    if (a.preview || state.workspace != a.workspace || state.failed) {
        ScreenScaffold(title, name, back) {
            when {
                a.preview -> WorkspaceNotice(s(R.string.logs), s(R.string.activity_unavailable))
                state.workspace != a.workspace -> Text(s(R.string.activity_loading), style = Body, color = Muted)
                else -> {
                    WorkspaceNotice(s(R.string.activity_failed), s(R.string.activity_storage_error), true)
                    BottomActions(s(R.string.refresh), { ActivityLog.open(a.workspace) }, icon = R.drawable.ic_refresh_cw)
                }
            }
        }
    } else content(state.journal, state.dropped)
}

@Composable
private fun UpdateActivityWindow(
    a: Actions, query: ActivityQuery, events: List<ActivityEvent>, now: MutableLongState,
    names: Map<ActivityKind,String>, results: Map<ActivityResultCode,String>,
) {
    if (query.period.millis == null || events.isEmpty() || a.covered || a.preview) return
    val entry = LocalLifecycleOwner.current as? NavBackStackEntry ?: return
    val navigation = LocalPickerNavigation.current ?: return
    val activity = LocalActivity.current as? ComponentActivity ?: return
    val selected by navigation.currentBackStackEntryAsState()
    if (selected !== entry || !LocalWindowInfo.current.isWindowFocused) return
    val window = LocalView.current
    val workspace = a.workspace
    val current by rememberUpdatedState(a)
    LaunchedEffect(entry,navigation,activity,window,workspace,query,events,names,results,now) {
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            entry.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive && window.isAttachedToWindow && window.hasWindowFocus() &&
                    navigation.currentBackStackEntry === entry && current.workspace == workspace &&
                    !current.covered && !current.preview) {
                    val observed = System.currentTimeMillis()
                    now.longValue = observed
                    val next = query.nextChangeInMillis(events,observed,names::getValue,results::getValue) ?: break
                    delay(next)
                }
            }
        }
    }
}

@Composable
fun ActivityLogs(a: Actions, name: String) {
    var settings by remember { mutableStateOf(false) }
    if (settings) {
        BackHandler { settings = false }
        LogPreferences(a, name) { settings = false }
        return
    }
    LogScreen(a, name, s(R.string.logs), a.back) { journal, dropped ->
        val scope = rememberCoroutineScope()
        var query by remember { mutableStateOf(ActivityQuery()) }
        var clear by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var exportSnapshot by remember { mutableStateOf<ActivityExport?>(null) }
        val export = rememberActivityExport(a)
        val names = ActivityKind.entries.associateWith { s(it.label()) }
        val results = ActivityResultCode.entries.associateWith { s(it.presentation().first) }
        val now = remember(journal.events,query) {
            mutableLongStateOf(if (query.period.millis == null) 0L else System.currentTimeMillis())
        }
        UpdateActivityWindow(a,query,journal.events,now,names,results)
        val observed = now.longValue
        val matching = remember(journal.events,query,names,results,observed) {
            query.select(journal.events,observed,names::getValue,results::getValue)
        }
        val zone = ZoneId.systemDefault()
        val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM).withZone(zone)
        val days = remember(matching, zone) {
            matching.groupBy { Instant.ofEpochMilli(it.time).atZone(zone).toLocalDate() }
        }
        ScreenScaffold(s(R.string.logs), name, a.back, scroll = false, trailing = {
            IconButton({ settings = true }) { Glyph(R.drawable.ic_settings, description = s(R.string.activity_storage)) }
        }, actions = {
            BottomActions(s(R.string.activity_export), {
                // Recheck elapsed time once before review, without adding rows not shown.
                val selected = if (query.period.millis == null) matching else {
                    val fresh = System.currentTimeMillis()
                    now.longValue = fresh
                    query.select(matching.asReversed(),fresh,names::getValue,results::getValue)
                }
                exportSnapshot = export(selected)
            }, s(R.string.activity_clear), { clear = true }, enabled = matching.isNotEmpty() && !busy,
                secondaryEnabled = journal.events.isNotEmpty() && !busy)
        }) {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                item {
                    ProjectSearch(query.text,s(R.string.activity_search)) { query = query.copy(text = it.take(120)) }
                    Spacer(Modifier.height(14.dp))
                    SegmentedTabs(activityResultFilters.map { s(it.second) },
                        activityResultFilters.indexOfFirst { it.first == query.result }) {
                        query = query.copy(result = activityResultFilters[it].first)
                    }
                    ActivityFilters(query,names) { query = it }
                    Spacer(Modifier.height(12.dp))
                    Text(s(when {
                        !journal.options.enabled -> R.string.activity_paused
                        journal.options.retain -> R.string.activity_encrypted
                        else -> R.string.activity_memory
                    }), style = Body, color = Muted)
                }
                if (dropped) item {
                    WorkspaceNotice(s(R.string.activity_warning), s(R.string.activity_overflow))
                }
                if (matching.isEmpty()) item {
                    WorkspaceNotice(s(R.string.activity_empty),
                        s(if (journal.events.isEmpty()) R.string.activity_empty_hint else R.string.activity_filter_hint))
                }
                days.forEach { (day, events) ->
                    item { SectionHeader(date.format(day)) }
                    items(events) { event ->
                        val (_, icon, tone) = event.result.presentation()
                        Card(radius = 16) {
                            ListRow(icon, names.getValue(event.kind), results.getValue(event.result), tone) {
                                Text(time.format(Instant.ofEpochMilli(event.time)), style = Small, color = tone.fg)
                            }
                        }
                    }
                }
                item {
                    Text(s(R.string.activity_export_note, matching.size), style = Body, color = Dim)
                }
            }
        }
        exportSnapshot?.let { selected ->
            ActivityExportFormats(selected.count,{ exportSnapshot = null }) { format ->
                exportSnapshot = null
                selected.write(format)
            }
        }
        if (clear) AlertDialog(onDismissRequest = { clear = false }, containerColor = SurfaceColor,
            title = { Text(s(R.string.activity_clear)) }, text = { Text(s(R.string.activity_clear_detail, name)) },
            dismissButton = { TextButton({ clear = false }) { Text(s(R.string.cancel_run)) } },
            confirmButton = { TextButton({
                clear = false
                busy = true
                scope.launch {
                    try { ActivityLog.revise(a.workspace) { it.copy(events = emptyList()) } }
                    finally { busy = false }
                }
            }) { Text(s(R.string.activity_clear), color = Red) } })
    }
}

@Composable
fun ActivityLogSettings(a: Actions, name: String) = LogPreferences(a, name, a.back)

@Composable
private fun LogPreferences(a: Actions, name: String, back: () -> Unit) {
    LogScreen(a, name, s(R.string.activity_storage), back) { journal, _ ->
        val scope = rememberCoroutineScope()
        var draft by remember { mutableStateOf(journal.options) }
        var busy by remember { mutableStateOf(false) }
        val limits = listOf(100, 500, 1500)
        val save = {
            if (!busy) {
                busy = true
                val approved = draft
                scope.launch {
                    try {
                        if (ActivityLog.revise(a.workspace) { it.configure(approved) }) back()
                    } finally { busy = false }
                }
            }
        }
        ScreenScaffold(s(R.string.activity_storage), name, back, actions = {
            BottomActions(s(R.string.activity_save), save, s(R.string.cancel_run), back,
                enabled = !busy && draft != journal.options, secondaryEnabled = !busy)
        }) {
            Rows {
                ToggleRow(R.drawable.ic_activity, s(R.string.activity_capture), s(R.string.activity_private), draft.enabled) {
                    draft = draft.copy(enabled = it)
                }
                ToggleRow(R.drawable.ic_lock, s(R.string.activity_keep), s(R.string.activity_keep_detail), draft.retain) {
                    draft = draft.copy(retain = it)
                }
            }
            SectionHeader(s(R.string.activity_limit))
            SegmentedTabs(limits.map { it.toString() }, limits.indexOf(draft.limit)) { draft = draft.copy(limit = limits[it]) }
            Spacer(Modifier.height(12.dp))
            if (draft.retain != journal.options.retain || draft.limit < journal.events.size) {
                WorkspaceNotice(s(R.string.activity_storage), s(R.string.activity_rotation_notice))
            }
            SectionHeader(s(R.string.activity_sources))
            Rows {
                ActivityKind.entries.forEach { kind ->
                    val included = kind in draft.sources
                    ToggleRow(R.drawable.ic_list_tree, s(kind.label()),
                        s(if (included) R.string.activity_included else R.string.activity_excluded), included) {
                        draft = draft.copy(sources = if (it) draft.sources + kind else draft.sources - kind)
                    }
                }
            }
        }
    }
}
