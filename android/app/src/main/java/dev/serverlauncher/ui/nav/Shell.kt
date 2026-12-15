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
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.*
import androidx.navigation.toRoute
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.screens.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

enum class Page { Home, Servers, Console, Docker, More, Quick, Phone, Android, Termux, Setup,
    Proot, Review, Overview, Add, General, Ssh, Trust, Power, Listeners,
    Files, Desktop, Scripts, Commands, Services, Logs, LogSettings, Apps, System, Http, Devices,
    Settings, Appearance, Keyboard, Shortcuts, Startup, Security, Protection, Backups, About, Diagnostics, Placeholder }

@Serializable
data class Route(val page: Page, val tab: Page, val project: String? = null)

private const val PANEL_WIDTH_FRACTION = 1f
private val tabs = listOf(Page.Home, Page.Servers, Page.Console, Page.Docker, Page.More)
private val icons = listOf(R.drawable.ic_house, R.drawable.ic_server, R.drawable.ic_terminal,
    R.drawable.ic_box, R.drawable.ic_layout_grid)

data class Host(val id: String, val name: String, val os: String, val detail: String, val online: Boolean, val info: Remote? = null, val config: HostConfig? = null, val identity: Identity? = null)

private fun projectId(workspace: String, port: Int) = "run_${workspace}_$port"

class Actions(val go: (Page) -> Unit, val back: () -> Unit, val panel: () -> Unit, val review: (Int) -> Unit, val workspace: String,
              val save: (HostConfig) -> Unit, val delete: (String) -> Unit,
              val unlock: (() -> Unit) -> Unit, val trust: (Inspection,Boolean,Boolean) -> Unit, val preview: Boolean, val identity: (() -> Unit) -> Unit, val connection: Connection?, val covered: Boolean, val recent: List<String>, val record: (String) -> Unit, val integration: Termux?, val servers: List<SavedServer>,
              val saveServer: (UShort, SavedServer?, () -> Unit) -> Unit,
              val openServer: (Int) -> Unit, val preferences: LauncherPreferences,
              val lock: () -> Unit, val canRestore: Boolean, val restored: () -> Unit) {
    val shortcuts: List<Shortcut> get() = preferences.shortcuts.mapNotNull { shortcutByName[it] }
    fun project(port: Int) = projectId(workspace,port)
}

@Composable
fun Shell(fixtures: List<Host>, linked: Boolean, samples: Samples? = null, start: Page? = null, panel: Boolean = false, initial: Workspaces? = null,
          lock: () -> Unit = {}, restored: () -> Unit = {},
          preferences: LauncherPreferences = rememberLauncherPreferences(preview = initial == null)) = LauncherTheme(preferences.appearance) {
    val nav = rememberNavController()
    val integration = if (initial != null) rememberTermux(stopWhenLocked = { preferences.requiresLock }) else null
    val isLinked = integration?.linked ?: linked
    val drawer = rememberDrawerState(if (panel) DrawerValue.Open else DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    // Freeze the start graph for this session so changing Startup never resets active editors.
    val first = remember { start ?: preferences.startPage }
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
                config.user, config.directory, "–", "–", false, "", data?.pins?.get(config.id).orEmpty()), config, data?.identities?.get(config.id))
        } ?: fixtures
    }
    val saved = hosts.find { it.id == active }
    val connection = rememberConnection(saved)
    val stats = connection?.stats
    val uptime = stats?.seconds?.toLong()?.let {
        if (it >= 86400) s(R.string.uptime_days, it / 86400, it / 3600 % 24)
        else s(R.string.uptime_hours, it / 3600, it / 60 % 60)
    }
    val host = if (saved == null || stats == null) saved else saved.copy(
        online = true, os = stats.os ?: saved.os, detail = s(R.string.latency_ms, stats.latencyMs.toLong()),
        info = saved.info?.copy(uptime = uptime ?: "–", services = stats.services?.toString() ?: "–",
            verified = saved.config?.strict == true))
    val close = { scope.launch { drawer.close() }; Unit }
    fun tabFor(page: Page) = when (page) {
            Page.More, Page.Termux, Page.Android, Page.Proot, Page.Setup, Page.Settings,
            Page.Appearance, Page.Keyboard, Page.Startup, Page.Security, Page.Protection, Page.Backups, Page.About, Page.Diagnostics,
            Page.Shortcuts, Page.Files, Page.Desktop, Page.Logs, Page.LogSettings, Page.Devices,
            Page.Services, Page.System, Page.Http, Page.Apps -> Page.More
            Page.Review, Page.Console, Page.Commands, Page.Scripts -> Page.Console
            Page.Placeholder -> current.tab
            Page.Servers, Page.Docker -> page
            else -> Page.Home
        }
    fun go(page: Page, project: String? = null) {
        val tab = tabFor(page)
        if (drawer.isOpen) close()
        nav.navigate(Route(page, tab, project)) {
            if (page in tabs && project == null) popUpTo(nav.graph.startDestinationId)
            launchSingleTop = true
        }
    }
    var busy by remember { mutableStateOf(false) }
    fun commit(change: () -> Unit, error: Int = R.string.save_error, kind: ActivityKind? = null, done: () -> Unit) {
        if (busy) return
        if (data == null) return go(Page.Placeholder)
        busy = true
        scope.launch {
            try {
                data = withContext(Dispatchers.IO) { change(); workspaces() }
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
    val actions = Actions({ go(it) }, {
        if (nav.previousBackStackEntry == null) go(Page.Home) else nav.popBackStack()
    }, { scope.launch { drawer.open() } },
        { go(Page.Review, projectId(active,it)) }, active,
        { config -> gated(config.unlock || saved?.config?.unlock == true && config.id == saved.id) {
            commit({ saveHost(config) }, kind = ActivityKind.Host) { go(Page.Home) }
        } },
        { id -> commit({ deleteHost(id) }, kind = ActivityKind.Host) { go(Page.Home) } },
        unlock, { inspection, replace, required -> gated(required || saved?.config?.unlock == true) {
            commit({ inspection.trustAndSave(replace) }, kind = ActivityKind.Security) { go(Page.Home) }
        } }, data == null,
        { operation -> gated(saved?.config?.unlock == true) { commit(operation, R.string.key_error, ActivityKind.Security) {} } }, connection, drawer.isOpen || drawer.targetValue == DrawerValue.Open,
        data?.recent.orEmpty(), { id -> commit({ recordAction(id) }) {} }, integration, data?.servers.orEmpty(),
        { port, server, done -> commit({ saveServer(active,port,server) }, kind = ActivityKind.Project, done = done) },
        { port -> go(Page.Servers, projectId(active,port)) }, preferences, lock,
        !busy && initial != null && active == "phone" && connection == null, restored)
    Scaffold(modifier = Modifier.imePadding(), containerColor = Background, contentWindowInsets = if (start == null) WindowInsets.safeDrawing else WindowInsets(top = 40.dp), bottomBar = {
        val labels = androidx.compose.ui.res.stringArrayResource(R.array.nav)
        Row(Modifier.fillMaxWidth().background(Nav).windowInsetsPadding(if (start == null) WindowInsets.navigationBars else WindowInsets(bottom = 28.dp)).heightIn(min = 64.dp)) {
            tabs.forEachIndexed { i, tab ->
                val selected = if (current.page == Page.Review && !isLinked) tab == Page.More else current.tab == tab
                Column(Modifier.weight(1f).heightIn(min = 64.dp).selectable(selected, role = Role.Tab) { go(tab) }.padding(vertical = 6.dp),
                    Arrangement.spacedBy(6.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                    Box(Modifier.size(58.dp,32.dp).background(if (selected) Selected else Nav, CircleShape),
                        Alignment.Center) { Glyph(icons[i], if (selected) Blue else Dim, 21) }
                    Text(labels[i], color = if (selected) Ink else Muted, style = type(12, if (selected) 600 else 400))
                }
            }
        }
    }) { padding ->
        ModalNavigationDrawer(modifier = Modifier.padding(padding), drawerState = drawer, drawerContent = {
            ModalDrawerSheet(drawerState = drawer, modifier = Modifier.fillMaxWidth(PANEL_WIDTH_FRACTION),
                drawerContainerColor = Background, drawerShape = androidx.compose.ui.graphics.RectangleShape,
                windowInsets = WindowInsets(0)) {
                Workspaces(preferences.checkHosts && drawer.isOpen && drawer.targetValue == DrawerValue.Open, hosts.map { if (it.id == active && host != null) host else it }, active, isLinked, samples?.devices.orEmpty(), { go(Page.Devices) }, close, { go(Page.Add) }) { id ->
                    fun selected() {
                        when (id) {
                            "phone" -> go(Page.Phone)
                            "termux" -> go(if (isLinked) Page.Termux else Page.Setup)
                            else -> go(Page.Home)
                        }
                    }
                    if (data == null) { previewId = id; selected() }
                    else commit({ setActive(id) }, kind = ActivityKind.Workspace, done = ::selected)
                }
            }
        }) {
            NavHost(nav, Route(first,tabFor(first))) {
                composable<Route> { e ->
                    val route = e.toRoute<Route>()
                    key(active) { Content(route.page, actions, host, isLinked, active == "termux", hosts.size, samples, route.project) }
                }
            }
        }
    }
}

@Composable
private fun Content(page: Page, actions: Actions, host: Host?, linked: Boolean, termux: Boolean, count: Int, samples: Samples?, project: String?) {
    val info = host?.info
    val name = host?.name ?: s(if (termux) R.string.termux else R.string.phone)
    if (page == Page.System) return SystemMonitor(actions, name)
    if (page == Page.Docker) return Docker(actions, name)
    if (page == Page.Http) return HTTP(actions, name)
    if (page == Page.Files) return Files(actions, name)
    if (page == Page.Devices) return Devices(actions, name)
    if (page == Page.Apps) return Applications(actions, name)
    if (page == Page.Console || page == Page.Commands || page == Page.Scripts)
        return Console(actions, name, when (page) { Page.Commands -> 1; Page.Scripts -> 2; else -> 0 })
    if (page == Page.Servers) return Servers(actions, name, project)
    if (page == Page.Desktop) return Desktop(actions, name)
    if (page == Page.Logs) return ActivityLogs(actions, name)
    if (page == Page.LogSettings) return ActivityLogSettings(actions, name)
    if (page == Page.Services) return Services(actions, name)
    if (page == Page.Protection && !actions.preview)
        return VaultSecurity(actions.back, actions.restored, actions.canRestore)
    if (page == Page.Security) return Security(actions)
    if (page == Page.Backups && !actions.preview) return Backups(actions.back, actions.restored, actions.canRestore)
    if (page == Page.Settings) return Settings(actions)
    if (page == Page.Appearance) return AppearanceSettings(actions)
    if (page == Page.Keyboard) return KeyboardShortcuts(actions)
    if (page == Page.About) return About(actions)
    if (page == Page.Diagnostics) return Diagnostics(actions)
    if (page == Page.Shortcuts) return ShortcutSettings(actions)
    if (page == Page.Startup) return StartupSettings(actions)
    if (page == Page.Home) return Home(actions, host, name, count, samples,
        if (!termux) Page.Phone else if (linked) Page.Termux else Page.Setup)
    if (page == Page.Quick) return Quick(actions, name, samples)
    if (page == Page.More) return More(actions, name, linked, host != null)
    if (page == Page.Phone || page == Page.Android) return Phone(actions, linked, page == Page.Android)
    if (page == Page.Termux && linked) return Runtime(actions, samples?.servers?.firstOrNull()?.let { "Projects / " + it.name } ?: "–")
    if (page == Page.Setup || !linked && page in listOf(Page.Termux,Page.Proot)) return Setup(actions, linked)
    if (page == Page.Proot && linked) return Proot(actions, samples?.servers?.firstOrNull()?.name)
    if (page == Page.Review) {
        samples?.servers?.firstOrNull { project == null || actions.project(it.port) == project }?.let { return Review(actions,it) }
        actions.servers.firstOrNull { host == null && actions.project(it.port.toInt()) == project }?.let {
            if (!linked) return Setup(actions,false) {}
            return Review(actions,Server(it.name,if (it.command.startsWith("python3 ")) "Python" else "Node.js",it.port.toInt(),false,R.drawable.ic_box,it.command,it.cwd))
        }
    }
    if (page == Page.Overview && host != null && info != null) return Overview(actions, host, info)
    if (page == Page.General || page == Page.Add || page == Page.Ssh)
        return General(actions, host.takeUnless { page == Page.Add }, page == Page.Ssh)
    if (page == Page.Trust && host != null && info != null) return Trust(actions, host.name, info.address, info.port, info.user, info.fingerprint)
    if (page == Page.Power && host != null && info != null) return Power(actions,host,info,samples)
    if (page == Page.Listeners) return Listeners(actions, name, samples)
    ScreenScaffold(s(R.string.pending), name, actions.back)
    { }
}
