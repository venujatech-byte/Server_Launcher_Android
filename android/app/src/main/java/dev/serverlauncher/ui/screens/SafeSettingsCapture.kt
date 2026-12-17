package dev.serverlauncher.ui.screens

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.toRoute
import dev.serverlauncher.R
import dev.serverlauncher.ScreenshotReportActivity
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.VaultOwners
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Appearance
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.nav.Route
import dev.serverlauncher.ui.theme.Tone
import java.lang.ref.WeakReference
import java.util.UUID

internal const val SETTINGS_CAPTURE_ACTION = "dev.serverlauncher.action.CAPTURE_SAFE_SETTINGS"
internal const val SETTINGS_CAPTURE_NONCE = "dev.serverlauncher.extra.SAFE_CAPTURE_NONCE"

internal enum class SafeSettingsScreen(val page: Page, val title: Int) {
    Keyboard(Page.Keyboard,R.string.opt_keys), Appearance(Page.Appearance,R.string.appearance)
}

internal class SafeSettingsCapture(
    val screen: SafeSettingsScreen, choice: Appearance, navigation: NavController,
    entry: NavBackStackEntry, private val ticket: Long,
) {
    val nonce = UUID.randomUUID().toString()
    val appearance = choice.copy(customAccent = null)
    private val nav = WeakReference(navigation)
    private val origin = WeakReference(entry)
    private val started = SystemClock.elapsedRealtime()

    fun current(): Boolean {
        val entry = origin.get() ?: return false
        return VaultLease.current(ticket) && nav.get()?.currentBackStackEntry === entry
    }

    fun timely() = SystemClock.elapsedRealtime() - started in 0L..3_000L && current()
    fun controller() = nav.get()
}

/** Only one ephemeral handoff, on main. Intents never contain a route or preference payload. */
internal object SafeSettingsCaptures {
    private var pending: SafeSettingsCapture? = null

    fun launch(activity: Activity, request: SafeSettingsCapture) {
        if (!request.timely() || pending?.timely() == true) return
        pending = request
        try {
            activity.startActivity(Intent(activity,ScreenshotReportActivity::class.java)
                .setAction(SETTINGS_CAPTURE_ACTION).putExtra(SETTINGS_CAPTURE_NONCE,request.nonce))
        } catch (_: ActivityNotFoundException) {
            if (pending === request) pending = null
        } catch (_: SecurityException) {
            if (pending === request) pending = null
        }
    }

    fun take(nonce: String?): SafeSettingsCapture? {
        val request = pending ?: return null
        if (nonce != request.nonce) return null // An old Activity must not consume a newer request.
        pending = null
        return request.takeIf { it.timely() }
    }
}

@Composable
internal fun SafeSettingsCaptureButton(a: Actions, target: SafeSettingsScreen) {
    if (a.preview || a.covered) return
    val activity = LocalActivity.current ?: return
    val nav = LocalPickerNavigation.current ?: return
    val entry = LocalLifecycleOwner.current as? NavBackStackEntry ?: return
    if (remember(entry) { entry.toRoute<Route>().page } != target.page) return
    val view = LocalView.current
    val lease by VaultLease.owners.state.collectAsState()
    if (lease.phase != VaultOwners.Phase.Open) return
    if (a.preferences.requiresLock) {
        InfoBanner(Tone.Quiet,s(R.string.settings_capture_title),s(R.string.settings_capture_locked))
        return
    }
    val ticket = lease.id
    val current by rememberUpdatedState(a)
    Rows {
        ListRow(R.drawable.ic_file_text,s(R.string.settings_capture_open),s(R.string.settings_capture_hint),onClick = {
            if (!current.preview && !current.covered && !current.preferences.requiresLock &&
                view.isAttachedToWindow && view.hasWindowFocus() && entry.lifecycle.currentState == Lifecycle.State.RESUMED &&
                nav.currentBackStackEntry === entry && VaultLease.current(ticket)) {
                SafeSettingsCaptures.launch(activity,SafeSettingsCapture(target,current.preferences.appearance,nav,entry,ticket))
            }
        })
    }
}

@Composable
internal fun SafeSettingsCaptureContent(capture: SafeSettingsCapture, exit: () -> Unit) {
    val owner by VaultLease.owners.state.collectAsState()
    val controller = capture.controller()
    if (owner.phase != VaultOwners.Phase.Open || controller == null || !capture.current()) {
        SideEffect(exit)
        return
    }
    DisposableEffect(capture,controller) {
        val watcher = NavController.OnDestinationChangedListener { _, _, _ -> if (!capture.current()) exit() }
        controller.addOnDestinationChangedListener(watcher)
        onDispose { controller.removeOnDestinationChangedListener(watcher) }
    }
    ScreenScaffold(s(capture.screen.title),s(R.string.settings_capture_title),exit,actions = {
        BottomActions(s(R.string.screenshot_report_close),exit)
    }) {
        InfoBanner(Tone.Info,s(R.string.screenshot_report_hint),
            s(if (capture.screen == SafeSettingsScreen.Appearance) R.string.settings_capture_presets
                else R.string.settings_capture_only))
        when (capture.screen) {
            SafeSettingsScreen.Keyboard -> KeyboardShortcutGuide()
            SafeSettingsScreen.Appearance -> AppearancePresets(capture.appearance,null)
        }
    }
}
