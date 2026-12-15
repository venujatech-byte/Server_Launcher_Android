package dev.serverlauncher.ui.nav

import android.content.Context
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
    Proot, Review, Overview, Add, General, Ssh, Trust, Power, Listeners, Placeholder }

@Serializable
data class Route(val page: Page, val tab: Page)

private const val PANEL_WIDTH_FRACTION = 1f
private val tabs = listOf(Page.Home, Page.Servers, Page.Console, Page.Docker, Page.More)
private val icons = listOf(R.drawable.ic_house, R.drawable.ic_server, R.drawable.ic_terminal,
    R.drawable.ic_box, R.drawable.ic_layout_grid)

data class Host(val id: String, val name: String, val os: String, val detail: String, val online: Boolean, val info: Remote? = null)

class Actions(val go: (Page) -> Unit, val back: () -> Unit, val panel: () -> Unit, val review: (Int) -> Unit)

@Composable
fun Shell(hosts: List<Host>, linked: Boolean, samples: Samples? = null, start: Page? = null, panel: Boolean = false) = LauncherTheme {
    val nav = rememberNavController()
    val drawer = rememberDrawerState(if (panel) DrawerValue.Open else DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val entry by nav.currentBackStackEntryAsState()
    val current = entry?.toRoute<Route>() ?: Route(Page.Home, Page.Home)
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("workspace", Context.MODE_PRIVATE) }
    var active by remember { mutableStateOf(if (start != null) hosts.first().id else prefs.getString("id", hosts.firstOrNull()?.id ?: "phone")) }
    val host = hosts.find { it.id == active }
    val close = { scope.launch { drawer.close() }; Unit }
    fun tabFor(page: Page) = when (page) {
            Page.More, Page.Termux, Page.Android, Page.Proot, Page.Setup -> Page.More
            Page.Review, Page.Console -> Page.Console
            Page.Placeholder -> current.tab
            Page.Servers, Page.Docker -> page
            else -> Page.Home
        }
    fun go(page: Page) {
        val tab = tabFor(page)
        if (drawer.isOpen) close()
        nav.navigate(Route(page, tab)) {
            if (page in tabs) popUpTo(nav.graph.startDestinationId)
            launchSingleTop = true
        }
    }
    var serverIndex by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    val actions = Actions(::go, { nav.popBackStack() }, { scope.launch { drawer.open() } }, { serverIndex = it; go(Page.Review) })
    Scaffold(containerColor = Background, contentWindowInsets = if (start == null) WindowInsets.safeDrawing else WindowInsets(top = 40.dp), bottomBar = {
        val labels = androidx.compose.ui.res.stringArrayResource(R.array.nav)
        Row(Modifier.fillMaxWidth().background(Nav).windowInsetsPadding(if (start == null) WindowInsets.navigationBars else WindowInsets(bottom = 28.dp)).height(64.dp)) {
            tabs.forEachIndexed { i, tab ->
                val selected = current.tab == tab
                Column(Modifier.weight(1f).fillMaxHeight().padding(top = 9.dp).selectable(selected, role = Role.Tab) { go(tab) },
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
                Workspaces(hosts, active, linked, samples?.devices.orEmpty(), { go(Page.Placeholder) }, close, { go(Page.Add) }) { id ->
                    prefs.edit().putString("id", id).apply()
                    active = id
                    when (id) {
                        "phone" -> go(Page.Phone)
                        "termux" -> go(if (linked) Page.Termux else Page.Setup)
                        else -> close()
                    }
                }
            }
        }) {
            NavHost(nav, Route(start ?: Page.Home,tabFor(start ?: Page.Home))) {
                composable<Route> { e ->
                    val page = e.toRoute<Route>().page
                    Content(page, actions, host, linked, active == "termux", hosts.size, samples, serverIndex)
                }
            }
        }
    }
}

@Composable
private fun Content(page: Page, actions: Actions, host: Host?, linked: Boolean, termux: Boolean, count: Int, samples: Samples?, serverIndex: Int) {
    val info = host?.info
    val name = host?.name ?: s(if (termux) R.string.termux else R.string.phone)
    if (page == Page.Home) return Home(actions, host, name, count, samples,
        if (!termux) Page.Phone else if (linked) Page.Termux else Page.Setup)
    if (page == Page.Quick) return Quick(actions, name, samples)
    if (page == Page.More) return More(actions, name, linked, host != null)
    if (page == Page.Phone || page == Page.Android) return Phone(actions, linked, page == Page.Android)
    if (page == Page.Termux && linked) return Runtime(actions, samples?.servers?.firstOrNull()?.let { "Projects / " + it.name } ?: "–")
    if (page == Page.Setup) return Setup(actions, linked)
    if (page == Page.Proot && linked) return Proot(actions, samples?.servers?.firstOrNull()?.name)
    if (page == Page.Review && samples != null) return Review(actions, samples.servers[serverIndex])
    if (page == Page.Overview && host != null && info != null) return Overview(actions, host, info)
    if (page == Page.General || page == Page.Add) return General(actions, host.takeUnless { page == Page.Add }, info.takeUnless { page == Page.Add }, false) {}
    if (page == Page.Ssh) return General(actions, host, info, true) { Ssh(actions,host) }
    if (page == Page.Trust && host != null && info != null) return Trust(actions, host, info)
    if (page == Page.Power && host != null && info != null) return Power(actions,host,info,samples)
    if (page == Page.Listeners) return Listeners(actions, name, samples)
    ScreenScaffold(s(R.string.pending), name, actions.back)
    { }
}
