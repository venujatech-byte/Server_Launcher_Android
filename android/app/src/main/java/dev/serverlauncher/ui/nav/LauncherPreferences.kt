package dev.serverlauncher.ui.nav

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import dev.serverlauncher.R

data class Shortcut(val page: Page, val label: Int, val icon: Int)

val shortcutByName = listOf(
    Shortcut(Page.Console, R.string.terminal, R.drawable.ic_terminal),
    Shortcut(Page.Files, R.string.files, R.drawable.ic_folder),
    Shortcut(Page.Desktop, R.string.desktop, R.drawable.ic_monitor),
    Shortcut(Page.Scripts, R.string.scripts, R.drawable.ic_scroll_text),
    Shortcut(Page.Services, R.string.services, R.drawable.ic_settings),
    Shortcut(Page.Listeners, R.string.ports, R.drawable.ic_network),
    Shortcut(Page.Logs, R.string.logs, R.drawable.ic_list_tree),
    Shortcut(Page.Docker, R.string.docker_title, R.drawable.ic_box),
    Shortcut(Page.Servers, R.string.servers, R.drawable.ic_server),
    Shortcut(Page.System, R.string.sensors, R.drawable.ic_chart_line),
    Shortcut(Page.Http, R.string.http, R.drawable.ic_globe),
    Shortcut(Page.Phone, R.string.phone, R.drawable.ic_smartphone)
).associateBy { it.page.name }

internal val initialPages = listOf(Page.Home, Page.Servers, Page.Console, Page.Docker, Page.System, Page.Apps)

internal fun validatedShortcuts(names: List<String>) =
    names.filter(shortcutByName::containsKey).distinct().take(3)

internal const val FOLLOW_ANDROID_THEME = 3
private val themeChoices = 0..8
private const val CUSTOM_ACCENT_KEY = "accentRgb"

data class Appearance(val theme: Int = 0, val accent: Int = 0, val size: Int = 0, val customAccent: Int? = null) {
    init {
        require(theme in themeChoices && accent in 0..3 && size in 0..2)
        require(customAccent == null || customAccent in 0..0xFFFFFF)
    }
}

private fun SharedPreferences.customAccent(): Int? = try {
    getInt(CUSTOM_ACCENT_KEY,-1).takeIf { it in 0..0xFFFFFF }
} catch (_: ClassCastException) { null }

/** Local display and navigation choices only. No workspace IDs, command text or secrets. */
@Stable
class LauncherPreferences internal constructor(private val prefs: SharedPreferences?) {
    var shortcuts by mutableStateOf(validatedShortcuts(prefs?.getString("shortcuts", "")?.split(',').orEmpty()))
        private set
    var startPage by mutableStateOf(initialPages.find { it.name == prefs?.getString("start", null) } ?: Page.Home)
        private set
    var autoConnect by mutableStateOf(prefs?.getBoolean("connect", false) == true)
        private set
    var checkHosts by mutableStateOf(prefs?.getBoolean("checkHosts", false) == true)
        private set

    var appearance by mutableStateOf(Appearance(
        prefs?.getInt("theme", 0)?.takeIf { it in themeChoices } ?: 0,
        prefs?.getInt("accent", 0)?.takeIf { it in 0..3 } ?: 0,
        prefs?.getInt("scale", 0)?.takeIf { it in 0..2 } ?: 0,
        prefs?.customAccent()
    ))
        private set

    fun appearance(next: Appearance) {
        prefs?.edit()?.putInt("theme",next.theme)?.putInt("accent",next.accent)
            ?.putInt("scale",next.size)?.also { edit ->
                val rgb = next.customAccent
                if (rgb == null) edit.remove(CUSTOM_ACCENT_KEY) else edit.putInt(CUSTOM_ACCENT_KEY,rgb)
            }?.apply()
        appearance = next
    }

    // Derived from the authenticated native format, never from a persisted UI flag.
    internal var vaultPassword by mutableStateOf(false)
    internal val requiresLock get() = appLock || vaultPassword

    var appLock by mutableStateOf(prefs?.getBoolean("protection", false) == true)
        private set
    var blockScreenshots by mutableStateOf(prefs?.getBoolean("private", false) == true)
        private set
    var idleMinutes by mutableIntStateOf(prefs?.getInt("idle", 5)?.takeIf { it in listOf(1, 5, 15) } ?: 5)
        private set

    internal fun protection(enabled: Boolean, blockCapture: Boolean, minutes: Int): Boolean {
        require(minutes in listOf(1, 5, 15))
        if (prefs == null || !prefs.edit().putBoolean("protection", enabled).putBoolean("private", blockCapture)
                .putInt("idle", minutes).commit()) return false
        appLock = enabled
        blockScreenshots = blockCapture
        idleMinutes = minutes
        return true
    }

    fun updateShortcuts(names: List<String>) {
        shortcuts = validatedShortcuts(names)
        prefs?.edit()?.putString("shortcuts", shortcuts.joinToString(","))?.apply()
    }

    fun startup(page: Page, connect: Boolean, check: Boolean) {
        require(page in initialPages)
        prefs?.edit()?.putString("start", page.name)?.putBoolean("connect", connect)
            ?.putBoolean("checkHosts", check)?.apply()
        startPage = page
        autoConnect = connect
        checkHosts = check
    }
}

@Composable
fun rememberLauncherPreferences(preview: Boolean = false): LauncherPreferences {
    val app = LocalContext.current.applicationContext
    return remember(app, preview) {
        LauncherPreferences(if (preview) null else app.getSharedPreferences("launcher.options", Context.MODE_PRIVATE))
    }
}
