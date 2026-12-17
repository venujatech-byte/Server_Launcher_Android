package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.Actions

/** Only one verified refusal may survive the Connected pane's link-state reset. */
internal class DeviceTermuxNotice(private val current: () -> Boolean) {
    private var review: Any? = null
    private var blocked by mutableStateOf(false)
    val shown get() = blocked && current()

    fun capture(): () -> Unit {
        clear()
        val token = Any()
        if (current()) review = token
        return {
            if (review === token && current()) {
                review = null
                blocked = true
            }
        }
    }

    fun finishReview() { review = null }
    fun clear() {
        finishReview()
        blocked = false
    }
}

@Composable
internal fun rememberDeviceTermuxNotice(a: Actions): DeviceTermuxNotice? {
    val app = a.integration ?: return null
    val nav = LocalPickerNavigation.current ?: return null
    val entry = LocalLifecycleOwner.current as? NavBackStackEntry ?: return null
    val view = LocalView.current
    val owner by VaultLease.owners.state.collectAsState()
    val workspace = a.workspace
    val ticket = owner.id
    val route by rememberUpdatedState(a)
    val notice = remember(app, nav, entry, view, workspace, ticket) {
        DeviceTermuxNotice {
            route.integration === app && route.workspace == workspace && route.deviceWorkspace &&
                !route.preview && !route.covered && VaultLease.current(ticket) &&
                nav.currentBackStackEntry === entry && entry.lifecycle.currentState == Lifecycle.State.RESUMED &&
                view.isAttachedToWindow && view.hasWindowFocus()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { notice.clear() }
    LaunchedEffect(a.covered) { if (a.covered) notice.clear() }
    DisposableEffect(notice) {
        val tree = view.viewTreeObserver
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { if (!it) notice.clear() }
        tree.addOnWindowFocusChangeListener(focus)
        onDispose {
            if (tree.isAlive) tree.removeOnWindowFocusChangeListener(focus)
            notice.clear()
        }
    }
    return notice
}
