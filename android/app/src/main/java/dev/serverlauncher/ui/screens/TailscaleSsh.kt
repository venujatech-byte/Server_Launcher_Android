package dev.serverlauncher.ui.screens

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewTreeObserver
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigation.NavBackStackEntry
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.ListRow
import dev.serverlauncher.ui.kit.protectedDialogPolicy
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.*

private class TailscaleDialogAttempt(val check: TailscaleSignIn, val ownsTap: (() -> Boolean)?) {
    val oneTap get() = ownsTap != null
}

/** A fresh explicit Overview tap may skip Review, never the server's approval or local Continue. */
@Composable
internal fun TailscaleSsh(
    a: Actions, owner: Connection,
    open: suspend (HostConfig,String,TailscaleCheck) -> Session,
    autoBrowser: Boolean = false,
    automatic: TailscaleArrival? = null,
) {
    val host = owner.host
    val config = host.config?.copy() ?: return
    val pin = host.info?.fingerprint ?: return
    val latest by rememberUpdatedState(a)
    fun current() = !latest.preview && !latest.covered && latest.connection === owner &&
        latest.workspace == host.id && config.id == host.id && owner.host.config == config &&
        owner.host.info?.fingerprint == pin && (automatic == null || automatic.sameOwner())
    if (!current() || config.port.toInt() != 22 || !hasVerifiedRoute(config.strict,config.address,pin)) return
    val destination = LocalLifecycleOwner.current
    val lifecycle = destination.lifecycle
    val activity = LocalActivity.current as? ComponentActivity
    val entry = destination as? NavBackStackEntry
    val nav = LocalPickerNavigation.current
    val pageWindow = LocalWindowInfo.current
    val pageView = LocalView.current
    val device = LocalAccess.current
    val scope = rememberCoroutineScope()
    var modal by remember(owner,config,pin) { mutableStateOf<TailscaleDialogAttempt?>(null) }
    var authWindow by remember(owner,config,pin) { mutableStateOf<WindowInfo?>(null) }
    var authView by remember(owner,config,pin) { mutableStateOf<View?>(null) }
    fun pageFocused() = pageView.isAttachedToWindow && pageView.hasWindowFocus() && pageWindow.isWindowFocused
    fun review(ownsTap: (() -> Boolean)? = null) = TailscaleDialogAttempt(
        TailscaleSignIn(scope,{ current() && ownsTap?.invoke() != false },
            { step ->
                lifecycle.currentState == Lifecycle.State.RESUMED && when {
                    automatic == null && ownsTap == null -> true
                    activity?.lifecycle?.currentState != Lifecycle.State.RESUMED -> false
                    step.showsInlineCheck(ownsTap != null) -> pageFocused()
                    else -> authWindow?.isWindowFocused == true &&
                        (ownsTap == null || authView?.let { it.isAttachedToWindow && it.hasWindowFocus() } == true)
                }
            },
            { latest.preferences.requiresLock },{ config.unlock && device?.challenge?.current == true },open),
        ownsTap = ownsTap,
    )

    fun beginReview() {
        if (modal != null || !current() || owner.busy || latest.verifiedSession != null) return
        val source = entry
        val navigator = nav
        val ticket = VaultLease.owners.state.value.id
        fun ownsTap() = current() && autoBrowser && !config.unlock && !latest.preferences.requiresLock &&
            source != null && navigator?.currentBackStackEntry === source && VaultLease.current(ticket)
        val oneTap = ownsTap() && activity?.lifecycle?.currentState == Lifecycle.State.RESUMED &&
            lifecycle.currentState == Lifecycle.State.RESUMED && pageFocused()
        authWindow = null
        authView = null
        modal = review(if (oneTap) ::ownsTap else null)
    }
    if (automatic != null) {
        var usedRetry by remember(owner) { mutableIntStateOf(0) }
        LaunchedEffect(owner,automatic.ready,automatic.retries) {
            val requested = automatic.retries != usedRetry
            usedRetry = automatic.retries
            if (!automatic.ready || !automatic.admit() || !current() || config.unlock || modal != null || owner.busy ||
                a.verifiedSession != null || owner.error == R.string.trust_needed) return@LaunchedEffect
            if (requested || owner.claimAutomatic()) { authWindow = null; modal = review() }
        }
    } else if (!owner.busy && a.verifiedSession == null) {
        if (autoBrowser) Card {
            ListRow(R.drawable.ic_shield,s(R.string.tail_use),s(R.string.tail_overview),onClick = ::beginReview)
        } else TextButton(::beginReview) { Text(s(R.string.tail_use)) }
    }

    val attempt = modal ?: return
    val check = attempt.check
    val unlock = rememberHostUnlock(a)
    DisposableEffect(check) { onDispose { check.stop() } }
    fun close() { check.stop(); modal = null }
    fun gated(action: () -> Unit) {
        val authorized: () -> Unit = { if (modal === attempt && check.ready()) action() }
        if (config.unlock) check.requestUnlock(unlock,authorized) else authorized()
    }
    val context = LocalContext.current
    val stage = check.step
    fun beginLogin() {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (modal !== attempt || check.step != TailscaleStep.Review || !check.ready()) return@launch
            try { owner.signInTailscale(check) }
            finally { if (modal === attempt && check.error == 0) modal = null }
        }
    }
    if (stage.showsInlineCheck(attempt.oneTap)) {
        val focused = pageWindow.isWindowFocused
        var nativeFocus by remember(attempt,pageView) { mutableStateOf(pageView.hasWindowFocus()) }
        DisposableEffect(attempt,pageView) {
            val observer = pageView.viewTreeObserver
            val listener = ViewTreeObserver.OnWindowFocusChangeListener { nativeFocus = it }
            observer.addOnWindowFocusChangeListener(listener)
            nativeFocus = pageView.hasWindowFocus()
            onDispose { if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener) }
        }
        val resumed = lifecycle.currentStateAsState().value == Lifecycle.State.RESUMED
        val activityResumed = activity?.lifecycle?.currentStateAsState()?.value == Lifecycle.State.RESUMED
        LaunchedEffect(attempt,stage,focused,nativeFocus,resumed,activityResumed) {
            if (stage == TailscaleStep.Review && focused && nativeFocus && resumed && activityResumed && check.ready())
                beginLogin()
        }
        // Overview already displays the connection status. Only the pending check can be cancelled here.
        TextButton(::close) { Text(s(R.string.cancel_run)) }
        return
    }
    // Only recoverable transport/no-approval errors on the original explicit one-tap route.
    // Host trust, policy refusal, invalid/stale login links and protected routes retain Review.
    val inlineRetry = stage.canRetryInline(
        sameTap = attempt.ownsTap?.invoke() == true,
        recoverable = check.error == R.string.tail_unreachable || check.error == R.string.tail_no_approval,
    )
    val confirm = when (stage) {
        TailscaleStep.Review -> if (automatic != null) null else R.string.tail_connect
        TailscaleStep.Continue -> R.string.tail_continue
        TailscaleStep.Failed -> if (inlineRetry) R.string.tail_retry_inline else R.string.tail_retry
        else -> null
    }
    fun confirmStep(failedDialogFocused: Boolean) {
        if (modal !== attempt || stage != check.step) return
        if (stage == TailscaleStep.Failed) {
            if (!owner.busy && current() && lifecycle.currentState == Lifecycle.State.RESUMED) {
                // No request runs inside the failed dialog's window. Dispose it first; the new
                // attempt can start only after its original page legitimately regains focus.
                val retryOwner = if (inlineRetry) {
                    val sameTap = attempt.ownsTap ?: return
                    if (!failedDialogFocused || !sameTap() ||
                        activity?.lifecycle?.currentState != Lifecycle.State.RESUMED) return
                    sameTap
                } else null
                check.stop()
                authWindow = null
                authView = null
                modal = review(retryOwner)
            }
            return
        }
        if (!check.ready()) return
        when (stage) {
            TailscaleStep.Review -> if (automatic == null) gated(::beginLogin)
            TailscaleStep.Continue -> gated(check::approve)
            else -> Unit
        }
    }
    AlertDialog(onDismissRequest = ::close,containerColor = SurfaceColor,
        properties = DialogProperties(dismissOnClickOutside = false,securePolicy = protectedDialogPolicy),
        title = { Text(s(R.string.tail_title),color = Ink) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(accountEndpoint(config.address,22,config.user),style = Mono,color = Ink)
                Text(pin,style = Mono,color = Muted)
                val message = when (stage) {
                    TailscaleStep.Review -> if (automatic != null) R.string.tail_wait else R.string.tail_review
                    TailscaleStep.Connecting -> R.string.tail_wait
                    TailscaleStep.Verify -> R.string.tail_verify
                    TailscaleStep.Browser -> R.string.tail_browser
                    TailscaleStep.Continue -> R.string.tail_approved
                    TailscaleStep.Failed -> check.error
                }
                Text(s(message),color = if (stage == TailscaleStep.Failed) Red else Ink,style = Body)
                if (stage == TailscaleStep.Review || stage == TailscaleStep.Verify) {
                    if (a.preferences.requiresLock) Text(s(R.string.tail_lock),color = Orange,style = Body)
                    else if (stage == TailscaleStep.Review && autoBrowser)
                        Text(s(R.string.tail_auto_browser),color = Muted,style = Body)
                    if (stage == TailscaleStep.Verify && check.browserUnavailable)
                        Text(s(R.string.tail_no_browser),color = Orange,style = Body)
                }
                if (stage == TailscaleStep.Review || stage == TailscaleStep.Failed)
                    TextButton({ close(); openTailscaleApp(context) }) { Text(s(R.string.tail_app)) }
            }
        },
        confirmButton = {
            // Only this focused dialog can authorize the browser or Continue after a challenge.
            val window = LocalWindowInfo.current
            val view = LocalView.current
            val focused = window.isWindowFocused
            val attached = authWindow === window && (!attempt.oneTap || authView === view)
            if (automatic != null || attempt.oneTap) SideEffect { authWindow = window; authView = view }
            if (automatic != null) {
                val resumed = lifecycle.currentStateAsState().value == Lifecycle.State.RESUMED
                LaunchedEffect(attempt,stage,window,focused,resumed,attached) {
                    if (stage == TailscaleStep.Review && focused && resumed && attached && check.ready()) beginLogin()
                }
            }
            if (stage == TailscaleStep.Verify) {
                fun browser(automatic: Boolean) {
                    if (modal !== attempt || !window.isWindowFocused || attempt.oneTap && !attached) return
                    check.launchBrowser(automatic) { url ->
                        context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))
                            .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
                    }
                }
                if (autoBrowser && !a.preferences.requiresLock) {
                    val resumed = lifecycle.currentStateAsState().value == Lifecycle.State.RESUMED
                    LaunchedEffect(check,window,resumed,focused,attached) {
                        if (resumed && focused) browser(true)
                    }
                }
                TextButton({ browser(false) },enabled = focused && (!attempt.oneTap || attached)) {
                    Text(s(R.string.tail_open))
                }
            } else if (confirm != null) {
                val liveDialogFocus = attached && focused && view.isAttachedToWindow && view.hasWindowFocus()
                TextButton({ confirmStep(attached && window.isWindowFocused &&
                    view.isAttachedToWindow && view.hasWindowFocus()) },
                    enabled = stage != TailscaleStep.Failed || !owner.busy && (!inlineRetry || liveDialogFocus)) {
                    Text(s(confirm))
                }
            }
        },
        dismissButton = { TextButton(::close) { Text(s(if (check.error == 0) R.string.cancel_run else R.string.back)) } })
}

/** Open the official app's entry point, without sharing this form or granting SSH access. */
internal fun openTailscaleApp(context: Context) {
    try {
        context.startActivity(Intent.makeMainActivity(
            ComponentName("com.tailscale.ipn","com.tailscale.ipn.MainActivity")))
    } catch (_: RuntimeException) {
        Toast.makeText(context,R.string.tail_no_app,Toast.LENGTH_LONG).show()
    }
}
