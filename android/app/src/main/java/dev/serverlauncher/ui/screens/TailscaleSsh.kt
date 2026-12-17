package dev.serverlauncher.ui.screens

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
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
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activity = LocalActivity.current as? ComponentActivity
    val device = LocalAccess.current
    val scope = rememberCoroutineScope()
    var modal by remember(owner,config,pin) { mutableStateOf<TailscaleSignIn?>(null) }
    var authWindow by remember(owner,config,pin) { mutableStateOf<WindowInfo?>(null) }
    fun review() = TailscaleSignIn(scope,::current,
        { lifecycle.currentState == Lifecycle.State.RESUMED && (automatic == null ||
            activity?.lifecycle?.currentState == Lifecycle.State.RESUMED && authWindow?.isWindowFocused == true) },
        { latest.preferences.requiresLock },{ config.unlock && device?.challenge?.current == true },open)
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
        val begin = { if (modal == null && current()) modal = review() }
        if (autoBrowser) Card {
            ListRow(R.drawable.ic_shield,s(R.string.tail_use),s(R.string.tail_overview),onClick = begin)
        } else TextButton(begin) { Text(s(R.string.tail_use)) }
    }

    val check = modal ?: return
    val unlock = rememberHostUnlock(a)
    DisposableEffect(check) { onDispose { check.stop() } }
    fun close() { check.stop(); modal = null }
    fun gated(action: () -> Unit) {
        val authorized: () -> Unit = { if (modal === check && check.ready()) action() }
        if (config.unlock) check.requestUnlock(unlock,authorized) else authorized()
    }
    val context = LocalContext.current
    val stage = check.step
    val confirm = when (stage) {
        TailscaleStep.Review -> if (automatic == null) R.string.tail_connect else null
        TailscaleStep.Continue -> R.string.tail_continue
        TailscaleStep.Failed -> R.string.tail_retry
        else -> null
    }
    fun beginLogin() {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (modal !== check || check.step != TailscaleStep.Review || !check.ready()) return@launch
            try { owner.signInTailscale(check) }
            finally { if (modal === check && check.error == 0) modal = null }
        }
    }
    fun confirmStep() {
        if (modal !== check || stage != check.step) return
        if (stage == TailscaleStep.Failed) {
            if (!owner.busy && current() && lifecycle.currentState == Lifecycle.State.RESUMED) {
                check.stop()
                authWindow = null
                modal = review()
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
                    TailscaleStep.Review -> if (automatic == null) R.string.tail_review else R.string.tail_wait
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
            // The security dialog owns focus after admission, not the underlying host screen.
            val window = LocalWindowInfo.current
            if (automatic != null) {
                val focused = window.isWindowFocused
                val resumed = lifecycle.currentStateAsState().value == Lifecycle.State.RESUMED
                val attached = authWindow === window
                SideEffect { authWindow = window }
                LaunchedEffect(check,stage,window,focused,resumed,attached) {
                    if (stage == TailscaleStep.Review && focused && resumed && attached && check.ready()) beginLogin()
                }
            }
            if (stage == TailscaleStep.Verify) {
                fun browser(automatic: Boolean) {
                    if (modal !== check || !window.isWindowFocused) return
                    check.launchBrowser(automatic) { url ->
                        context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))
                            .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
                    }
                }
                if (autoBrowser && !a.preferences.requiresLock) {
                    val resumed = lifecycle.currentStateAsState().value == Lifecycle.State.RESUMED
                    val focused = window.isWindowFocused
                    LaunchedEffect(check,window,resumed,focused) {
                        if (resumed && focused) browser(true)
                    }
                }
                TextButton({ browser(false) },enabled = window.isWindowFocused) { Text(s(R.string.tail_open)) }
            } else if (confirm != null) {
                TextButton(::confirmStep,enabled = stage != TailscaleStep.Failed || !owner.busy) { Text(s(confirm)) }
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
