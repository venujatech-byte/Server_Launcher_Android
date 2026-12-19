package dev.serverlauncher.ui.nav

import androidx.annotation.Keep
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.connectTailscaleAutomatically
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource as s
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.screens.*
import kotlinx.serialization.Serializable

@Keep
enum class Page { Home, Servers, Console, Docker, More, Quick, Phone, Android, Termux, Setup,
    Proot, Review, Overview, Add, General, Ssh, Trust, Power, Listeners,
    Files, PhoneFiles, Desktop, Scripts, Commands, Services, Logs, LogSettings, Apps, System, Http, Devices,
    Settings, Appearance, Keyboard, Shortcuts, Startup, Security, Protection, Backups, About, Diagnostics, Placeholder, DeviceTermuxSetup, Ports, DesktopServiceManager }

@Serializable
data class Route(val page: Page, val tab: Page, val project: String? = null)

/** A verified foreground attempt already owns this destination's connection UI. */
internal val LocalManagedSshPending = staticCompositionLocalOf { false }
/** This route has a live, explicit retry, even if the prior attempt left no error. */
internal val LocalManagedSshRetry = staticCompositionLocalOf { false }
/** The selected host policy owns authentication choices, even when a managed attempt is blocked. */
internal val LocalManagedSshConfigured = staticCompositionLocalOf { false }

private val remoteWorkspacePages = setOf(
    Page.Servers, Page.Console, Page.Commands, Page.Scripts, Page.Docker, Page.Apps, Page.System,
    Page.Files, Page.Desktop, Page.DesktopServiceManager, Page.Services, Page.Listeners, Page.Ports, Page.Http, Page.Devices, Page.Power,
)

@Composable
internal fun Destination(route: Route, a: Actions, host: Host?, linked: Boolean, count: Int, samples: Samples?) {
    if (!a.deviceWorkspace && route.page in remoteWorkspacePages && host != null && !a.preview) {
        val saved = a.connection?.host
        val exact = host.id == saved?.id && host.config == saved?.config &&
            host.info?.fingerprint == saved?.info?.fingerprint
        val auto = HostAutoConnect(a,a.connection,exact,::connectTailscaleAutomatically)
        val disconnected = a.verifiedSession == null
        val busy = a.connection?.busy == true
        val pending = auto.managed && disconnected && auto.blocked == 0 && (auto.reconnecting || busy)
        val retry = auto.retry.takeIf { auto.managed && disconnected && !pending }
        Column(Modifier.fillMaxSize()) {
            if (auto.managed && disconnected) {
                val status = when {
                    auto.reconnecting -> R.string.ssh_reconnecting
                    busy -> R.string.connecting
                    auto.blocked != 0 -> auto.blocked
                    else -> a.connection?.error ?: 0
                }
                if (status != 0 || retry != null) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(s(if (status == 0) R.string.ssh_retry_ready else status),
                        Modifier.weight(1f),color = Muted,style = Body)
                    retry?.let { TextButton(it) { Text(s(R.string.host_auto_retry)) } }
                }
            }
            CompositionLocalProvider(LocalManagedSshPending provides pending, LocalManagedSshRetry provides (retry != null),
                LocalManagedSshConfigured provides auto.managed) {
                Box(Modifier.weight(1f)) { DestinationContent(route,a,host,linked,count,samples) }
            }
        }
    } else DestinationContent(route,a,host,linked,count,samples)
}

@Composable
private fun DestinationContent(route: Route, a: Actions, host: Host?, linked: Boolean, count: Int, samples: Samples?) {
    val termux = a.workspace == "termux"
    val info = host?.info
    val name = host?.name ?: s(if (termux) R.string.termux else R.string.phone)
    val project = route.project
    when (route.page) {
        Page.Home -> when {
            host == null -> Home(a, name, count, if (!termux) Page.Phone else if (linked) Page.Termux else Page.Setup, linked)
            info != null -> RemoteOverview(a, host, info, home = true, linked = linked)
            else -> MissingTarget(a, name)
        }
        Page.Servers -> Servers(a, name, project, samples)
        Page.Docker -> Docker(a, name)
        Page.Console -> Console(a, name, 0)
        Page.Commands -> Console(a, name, 1)
        Page.Scripts -> Console(a, name, 2)
        Page.More -> More(a, name, linked, host != null)
        Page.Quick -> Quick(a, name, samples)
        Page.Phone, Page.Android -> Phone(a, linked, route.page == Page.Android)
        Page.Termux -> if (!linked) Setup(a, false)
            else Runtime(a, samples?.servers?.firstOrNull()?.let { "Projects / " + it.name } ?: "–")
        Page.Proot -> {
            val app = a.integration
            val enteredLinked = remember(app) { linked }
            if (linked) Proot(a, samples?.servers?.firstOrNull()?.name)
            else {
                // Carry this refresh denial across the swap, never into a later visit.
                val denial = app?.linkError?.takeIf { enteredLinked && it == app.profileError }
                Setup(a, false, initialFailure = denial)
            }
        }
        Page.Setup -> Setup(a, linked)
        Page.DeviceTermuxSetup -> if (a.deviceWorkspace && !a.preview) Setup(a, false, onLinked = a.back)
            else MissingTarget(a, name)
        Page.Review -> ProjectReview(a, name, project, samples, linked)
        Page.Add -> General(a, null, false)
        Page.General, Page.Ssh -> if (host != null) General(a, host, route.page == Page.Ssh)
            else MissingTarget(a, name)
        Page.Overview -> if (host != null && info != null) RemoteOverview(a, host, info, home = false, linked = linked)
            else MissingTarget(a, name)
        Page.Trust -> if (host != null && info != null)
            Trust(a, host.name, info.address, info.port, info.user, info.fingerprint)
            else MissingTarget(a, name)
        Page.Power -> if (host != null && info != null) Power(a, host, info, samples)
            else MissingTarget(a, name)
        Page.Listeners -> Listeners(a, name, samples)
        Page.Ports -> if (a.deviceWorkspace) PhonePorts(a, name) else Listeners(a, name, samples, startOnManaged = true)
        Page.Files -> Files(a, name)
        Page.PhoneFiles -> Files(a, name, startOnPhone = true)
        Page.Desktop -> {
            val requested = DesktopServiceTarget.parse(project,a.workspace)
            if (project != null && requested == null) MissingTarget(a,name)
            else Desktop(a,name,requested)
        }
        Page.DesktopServiceManager -> {
            val requested = DesktopServiceTarget.parse(project,a.workspace)
            if (requested != null && host != null && !a.preview) DesktopServiceManager(a,requested)
            else MissingTarget(a,name)
        }
        Page.Services -> Services(a, name)
        Page.Logs -> ActivityLogs(a, name)
        Page.LogSettings -> ActivityLogSettings(a, name)
        Page.Apps -> Applications(a, name)
        Page.System -> SystemMonitor(a, name)
        Page.Http -> HTTP(a, name)
        Page.Devices -> Devices(a, name)
        Page.Settings -> Settings(a)
        Page.Appearance -> AppearanceSettings(a)
        Page.Keyboard -> KeyboardShortcuts(a)
        Page.Shortcuts -> ShortcutSettings(a)
        Page.Startup -> StartupSettings(a)
        Page.Security -> Security(a)
        Page.Protection -> if (a.preview) MissingTarget(a, name) else VaultSecurity(a.back, a.lock, a.canRestore)
        Page.Backups -> if (a.preview) MissingTarget(a, name) else Backups(a.back, a.restored, a.canRestore)
        Page.About -> About(a)
        Page.Diagnostics -> Diagnostics(a)
        Page.Placeholder -> MissingTarget(a, name)
    }
}

@Composable
private fun ProjectReview(a: Actions, name: String, id: String?, samples: Samples?, linked: Boolean) {
    if (a.preview) {
        val example = samples?.servers?.firstOrNull { id == null || a.project(it.port) == id }
        if (example != null) return Review(a, example)
    }
    // A stale host route must never select an unrelated local project on the same port.
    if (!a.deviceWorkspace) return MissingTarget(a, name)
    val project = a.servers.firstOrNull { a.project(it.port.toInt()) == id } ?: return MissingTarget(a, name)
    if (!linked) return Setup(a, false) {}
    Review(a, Server(project.name, if (project.command.startsWith("python3 ")) "Python" else "Node.js",
        project.port.toInt(), false, R.drawable.ic_box, project.command, project.cwd))
}

@Composable
private fun MissingTarget(a: Actions, name: String) {
    val title = s(if (a.preview) R.string.preview else R.string.workspaces)
    ScreenScaffold(title, name, a.back) {
        WorkspaceNotice(title, s(if (a.preview) R.string.read_only_preview else R.string.target_changed))
        if (!a.preview) Rows {
            ListRow(R.drawable.ic_server, s(R.string.switch_workspace), s(R.string.choose), onClick = a.panel)
        }
    }
}
