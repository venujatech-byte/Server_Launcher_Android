package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.ui.nav.Actions

/** A verified refusal may outlive its local review, never the foreground screen owner. */
internal class TermuxDenialNotice(private val current: () -> Boolean) {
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
    fun clearRefusal() { blocked = false }
    fun clear() {
        finishReview()
        clearRefusal()
    }
}

@Composable
internal fun rememberTermuxDenialNotice(a: Actions): TermuxDenialNotice? {
    val app = a.integration ?: return null
    val nav = LocalPickerNavigation.current ?: return null
    val entry = LocalLifecycleOwner.current as? NavBackStackEntry ?: return null
    val view = LocalView.current
    val owner by VaultLease.owners.state.collectAsState()
    val workspace = a.workspace
    val ticket = owner.id
    val route by rememberUpdatedState(a)
    val notice = remember(app, nav, entry, view, workspace, ticket) {
        TermuxDenialNotice {
            route.integration === app && route.workspace == workspace && route.deviceWorkspace &&
                !route.preview && !route.covered && VaultLease.current(ticket) &&
                nav.currentBackStackEntry === entry && entry.lifecycle.currentState == Lifecycle.State.RESUMED &&
                view.isAttachedToWindow && view.hasWindowFocus()
        }
    }
    // Relinking invalidates old help, not a currently armed review on initial composition.
    LaunchedEffect(notice, app.linked) { if (app.linked) notice.clearRefusal() }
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

@Composable
internal fun TermuxDenialBanner(notice: TermuxDenialNotice?) {
    if (notice?.shown == true)
        WorkspaceNotice(s(R.string.link_termux), s(R.string.device_termux_opt_out), true)
}
