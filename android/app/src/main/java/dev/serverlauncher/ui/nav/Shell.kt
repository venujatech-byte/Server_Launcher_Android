package dev.serverlauncher.ui.nav

import android.widget.Toast
import dev.serverlauncher.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.server_launcher_core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.*
import androidx.navigation.toRoute
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.screens.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.launch

private const val PANEL_WIDTH_FRACTION = 0.75f
private val tabs = initialPages
private val icons = listOf(R.drawable.ic_house, R.drawable.ic_server, R.drawable.ic_terminal,
    R.drawable.ic_box, R.drawable.ic_chart_line, R.drawable.ic_layout_grid)

data class Host(val id: String, val name: String, val os: String, val detail: String, val online: Boolean, val info: Remote? = null, val config: HostConfig? = null, val identity: Identity? = null,
    val autoMode: HostAutoMode? = null)

private fun projectId(workspace: String, port: Int) = "run_${workspace}_$port"

internal fun showHostAfterSave(from: Page, host: HostConfig?) =
    host != null && (from == Page.Home || host.passwordAuth ||
        host.port.toInt() == 22 && (from == Page.Add || from == Page.Overview))

class Actions(val go: (Page) -> Unit, val back: () -> Unit, val panel: () -> Unit, val review: (Int) -> Unit, val workspace: String,
              val save: (HostConfig) -> Unit, val delete: (String) -> Unit,
              val unlock: (() -> Unit) -> Unit, val trust: (Inspection,Boolean,Boolean) -> Unit, val preview: Boolean, val identity: (() -> Unit) -> Unit, val connection: Connection?, val covered: Boolean, val recent: List<String>, val record: (String) -> Unit, val integration: Termux?, val servers: List<SavedServer>,
              val saveServer: (UShort, SavedServer?, () -> Unit) -> Unit,
              val openServer: (Int) -> Unit, val preferences: LauncherPreferences,
              val lock: () -> Unit, val canRestore: Boolean, val restored: () -> Unit,
              internal val writeCredential: (suspend (() -> Unit) -> Boolean)? = null,
              internal val openDesktopTarget: ((manager: Boolean, target: String) -> Unit)? = null) {
    val shortcuts: List<Shortcut> get() = preferences.shortcuts.mapNotNull { shortcutByName[it] }
    fun project(port: Int) = projectId(workspace,port)
}

@Composable
internal fun Shell(fixtures: List<Host>, linked: Boolean, samples: Samples? = null, start: Page? = null, panel: Boolean = false, initial: Workspaces? = null,
          lock: () -> Unit = {}, restored: () -> Unit = {},
          preferences: LauncherPreferences = rememberLauncherPreferences(preview = initial == null),
          observeConnection: ((Connection?) -> Unit)? = null) = LauncherTheme(preferences.appearance) {
    val nav = rememberNavController()
    val integration = if (initial != null) rememberTermux(stopWhenLocked = { preferences.requiresLock }) else null
    val isLinked = integration?.linked ?: linked
    val drawer = rememberDrawerState(if (panel) DrawerValue.Open else DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val entry by nav.currentBackStackEntryAsState()
    val current = entry?.toRoute<Route>() ?: Route(Page.Home, Page.Home)
    val context = LocalContext.current
    var data by remember { mutableStateOf(initial) }
    var previewId by remember { mutableStateOf(fixtures.firstOrNull()?.id ?: "phone") }
    val active = data?.active ?: previewId
    if (initial != null) DisposableEffect(active) {
        ActivityLog.open(active)
        onDispose { ActivityLog.close(active) }
    }
    val hosts = remember(data, fixtures) {
        data?.hosts?.map { config ->
            Host(config.id, config.name, config.address, "–", false, Remote(config.address, config.port.toInt(),
                config.user, config.directory, "–", "–", false, "", data?.pins?.get(config.id).orEmpty()), config, data?.identities?.get(config.id), data?.autoModes?.get(config.id))
        } ?: fixtures
    }
    val saved = hosts.find { it.id == active }
    val connection = rememberConnection(saved)
    // An offline fixture can observe the real owner without replacing its lifecycle or routing.
    if (observeConnection != null) SideEffect { observeConnection(connection) }
    val close = { scope.launch { drawer.close() }; Unit }
    fun tabFor(page: Page) = when (page) {
            Page.Review, Page.Console, Page.Commands, Page.Scripts -> Page.Console
            Page.Servers, Page.Docker, Page.System, Page.Apps -> page
            Page.Placeholder, Page.Listeners, Page.Ports -> current.tab.takeIf { it in tabs } ?: Page.Home
            else -> Page.Home
        }
    // Routes share a destination class. Keep the exact starting arguments for stack operations.
    val startRoute = remember {
        val page = start ?: preferences.startPage
        Route(page, tabFor(page))
    }
    fun go(page: Page, project: String? = null, resetStack: Boolean = false) {
        if (drawer.isOpen) close()
        val destination = Route(page, tabFor(page), project)
        if (nav.currentBackStackEntry?.toRoute<Route>() == destination &&
            (!resetStack || destination == startRoute)) return
        val reset = resetStack || page in tabs && project == null
        if (reset && destination == startRoute && nav.popBackStack(startRoute, inclusive = false)) return
        nav.navigate(destination) {
            if (reset) popUpTo(startRoute)
        }
    }
    var busy by remember { mutableStateOf(false) }
    var probeRoster by remember { mutableStateOf(initial.probeRoster()) }
    val currentRoster = probeRoster
    val startupReachability = startupWorkspaceReachability(currentRoster, preferences.checkHosts) {
        probeRoster === currentRoster && preferences.checkHosts
    }
    suspend fun refreshAfter(change: () -> Unit) {
        val updated = withContext(Dispatchers.IO) { change(); workspaces() }
        // Retire admission for a real roster edit before exposing any updated rows. A later
        // edit back to identical contents must not make the old token current again.
        probeRoster = updated.probeRoster(probeRoster)
        data = updated
    }
    // Await the caller-owned secret operation, without deferring it behind another unlock prompt.
    suspend fun writeCredential(change: () -> Unit): Boolean {
        if (busy || data == null) return false
        busy = true
        try {
            refreshAfter(change)
            ActivityLog.record(active,ActivityKind.Security)
            return true
        } finally { busy = false }
    }
    fun commit(change: () -> Unit, error: Int = R.string.save_error, kind: ActivityKind? = null, done: () -> Unit) {
        if (busy) return
        if (data == null) return go(Page.Placeholder)
        busy = true
        scope.launch {
            try {
                refreshAfter(change)
                kind?.let { ActivityLog.record(active, it) }
                done()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                kind?.let { ActivityLog.record(active, it, ActivityResultCode.Failed) }
                Toast.makeText(context, error, Toast.LENGTH_LONG).show()
            } finally { busy = false }
        }
    }
    val activity = androidx.activity.compose.LocalActivity.current as? dev.serverlauncher.MainActivity
    val shortcut by rememberUpdatedState<(Int) -> Boolean> { code ->
        val target = keyPages[code]
        if (target == null || busy || data == null || drawer.isOpen) false
        else { go(target); true }
    }
    DisposableEffect(activity) {
        activity?.keyboard = { shortcut(it) }
        onDispose { activity?.keyboard = null }
    }
    val unlock = rememberUnlock()
    fun gated(required: Boolean, operation: () -> Unit) {
        if (required && data != null) unlock(operation) else operation()
    }
    fun afterSave() {
        val selected = data?.hosts?.firstOrNull { it.id == data?.active }
        // A new entry also discards the just-completed fingerprint inspection.
        if (showHostAfterSave(current.page,selected)) nav.navigate(Route(Page.Home, Page.Home)) {
            popUpTo(startRoute) { inclusive = startRoute.page == Page.Home }
        } else go(Page.Home)
    }
    val actions = Actions({ go(it) }, {
        if (nav.previousBackStackEntry == null) go(Page.Home) else nav.popBackStack()
    }, { scope.launch { drawer.open() } },
        { go(Page.Review, projectId(active,it)) }, active,
        { config -> gated(config.unlock || saved?.config?.unlock == true && config.id == saved.id) {
            commit({ saveHost(config) }, kind = ActivityKind.Host, done = ::afterSave)
        } },
        { id -> commit({ deleteHost(id) }, kind = ActivityKind.Host) { go(Page.Home) } },
        unlock, { inspection, replace, required -> gated(required || saved?.config?.unlock == true) {
            commit({ inspection.trustAndSave(replace) }, kind = ActivityKind.Security) {
                connection?.keyReviewed()
                afterSave()
            }
        } }, data == null,
        { operation -> gated(saved?.config?.unlock == true) { commit(operation, R.string.key_error, ActivityKind.Security) {} } }, connection, drawer.isOpen || drawer.targetValue == DrawerValue.Open,
        data?.recent.orEmpty(), { id -> commit({ recordAction(id) }) {} }, integration, data?.servers.orEmpty(),
        { port, server, done -> commit({ saveServer(active,port,server) }, kind = ActivityKind.Project, done = done) },
        { port -> go(Page.Servers, projectId(active,port)) }, preferences, lock,
        !busy && initial != null && active == "phone" && connection == null, restored, ::writeCredential,
        { manager, target -> go(if (manager) Page.DesktopServiceManager else Page.Desktop,target) })
    val host = actions.displayHost(saved)
    Scaffold(modifier = Modifier.imePadding(), containerColor = Background, contentWindowInsets = if (start == null) WindowInsets.safeDrawing else WindowInsets(top = 40.dp), bottomBar = {
        val labels = androidx.compose.ui.res.stringArrayResource(R.array.nav)
        val selectedTab = current.tab.takeIf { it in tabs } ?: Page.Home
        Row(Modifier.fillMaxWidth().background(Nav).windowInsetsPadding(if (start == null) WindowInsets.navigationBars else WindowInsets(bottom = 28.dp)).heightIn(min = 64.dp)) {
            tabs.forEachIndexed { i, tab ->
                val selected = tab == selectedTab
                Column(Modifier.weight(1f).heightIn(min = 64.dp).selectable(selected, role = Role.Tab) { go(tab) }.padding(vertical = 6.dp),
                    Arrangement.spacedBy(6.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                    Box(Modifier.size(58.dp,32.dp).background(if (selected) Selected else Nav, CircleShape),
                        Alignment.Center) { Glyph(icons[i], if (selected) Blue else Dim, 21) }
                    Text(labels[i], color = if (selected) Ink else Muted, style = type(12, if (selected) 600 else 400),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }) { padding ->
        ModalNavigationDrawer(modifier = Modifier.padding(padding), drawerState = drawer, drawerContent = {
            ModalDrawerSheet(drawerState = drawer, modifier = Modifier.fillMaxWidth(PANEL_WIDTH_FRACTION),
                drawerContainerColor = Background, drawerShape = androidx.compose.ui.graphics.RectangleShape,
                windowInsets = WindowInsets(0)) {
                Workspaces(drawer.isOpen && drawer.targetValue == DrawerValue.Open,
                    hosts.map { if (it.id == active && host != null) host else it }, active, isLinked,
                    samples?.devices.orEmpty(), { go(Page.Devices) }, close, { go(Page.Add) },
                    reachability = startupReachability) { id ->
                    fun selected() {
                        val page = when (id) {
                            "termux" -> if (isLinked) Page.Termux else Page.Setup
                            else -> Page.Home
                        }
                        // A detail can have the same route arguments under a different owner.
                        go(page, resetStack = id != active)
                    }
                    if (data == null) { previewId = id; selected() }
                    else commit({ setActive(id) }, kind = ActivityKind.Workspace, done = ::selected)
                }
            }
        }) {
            NavHost(nav, startRoute) {
                composable<Route> { e ->
                    val route = e.toRoute<Route>()
                    key(active) {
                        CompositionLocalProvider(LocalPickerNavigation provides nav) {
                            Destination(route, actions, host, isLinked, hosts.size, samples)
                        }
                    }
                }
            }
        }
    }
}
