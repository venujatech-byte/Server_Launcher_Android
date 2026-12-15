package dev.serverlauncher

import android.os.SystemClock
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Shell
import dev.serverlauncher.ui.nav.rememberLauncherPreferences
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import uniffi.server_launcher_core.Workspaces

@Composable
fun LiveLauncher() {
    val prefs = rememberLauncherPreferences()
    val app = LocalContext.current.applicationContext
    val activity = LocalActivity.current as MainActivity
    val access = rememberDeviceAccess()
    val state = rememberSaveableStateHolder()
    var ticket by remember { mutableLongStateOf(0L) }
    var initial by remember { mutableStateOf<Workspaces?>(null) }
    var failed by remember { mutableStateOf(false) }
    var afterRestore by remember { mutableStateOf(false) }
    var unlockedAt by remember { mutableLongStateOf(0L) }

    fun open() {
        if (ticket != 0L) return
        failed = false
        ticket = VaultLease.claim()
        unlockedAt = SystemClock.elapsedRealtime()
    }

    fun retire(restored: Boolean = false) {
        if (ticket != 0L) VaultLease.retire(ticket)
        initial = null
        failed = false
        ticket = 0L
        if (restored) {
            // Never return to a stale editor or a submitted restore after a data change.
            state.removeState("workspace")
            afterRestore = true
        }
    }

    val secure = prefs.appLock || prefs.hidePreviews
    DisposableEffect(activity, secure) {
        val acquired = secure && (activity.window.attributes.flags and FLAG_SECURE == 0)
        if (acquired) activity.window.addFlags(FLAG_SECURE)
        onDispose { if (acquired) activity.window.clearFlags(FLAG_SECURE) }
    }

    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && prefs.appLock && !access.challenge.current) retire()
        }
        activity.lifecycle.addObserver(observer)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            if (ticket != 0L) VaultLease.retire(ticket)
        }
    }
    LaunchedEffect(Unit) { if (!prefs.appLock) open() }
    LaunchedEffect(ticket, prefs.appLock, prefs.idleMinutes) {
        if (!prefs.appLock || ticket == 0L) return@LaunchedEffect
        while (true) {
            val now = SystemClock.elapsedRealtime()
            if (!access.challenge.current && (idleExpired(now, maxOf(activity.lastInteraction, unlockedAt), prefs.idleMinutes)
                    || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))) {
                retire()
                break
            }
            delay(1_000L)
        }
    }
    LaunchedEffect(ticket) {
        val opening = ticket
        if (opening == 0L) return@LaunchedEffect
        val data = try {
            withContext(Dispatchers.IO) { VaultLease.open(app, opening) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (ticket != opening || !VaultLease.current(opening)) return@LaunchedEffect
        if (data == null) {
            retire()
            failed = true
        } else {
            initial = data
            afterRestore = false
            maybeCreateDeviceBackup(app)
        }
    }
    CompositionLocalProvider(LocalAccess provides access) {
        val data = initial
        if (data != null) {
            state.SaveableStateProvider("workspace") {
                Shell(emptyList(), linked = false, initial = data, preferences = prefs,
                    lock = { retire() }, restored = { retire(restored = true) })
            }
        } else LauncherTheme(prefs.appearance) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                Arrangement.spacedBy(20.dp)) {
                Text(stringResource(R.string.app_name), style = Title)
                if (ticket != 0L) Text(stringResource(R.string.guard_busy), color = Muted, style = Body)
                else {
                    if (failed) Text(stringResource(R.string.storage_error), style = Body, color = Red)
                    if (prefs.appLock) InfoBanner(Tone.Info, stringResource(R.string.guard_locked),
                        stringResource(R.string.guard_locked_detail), R.drawable.ic_lock)
                    else if (afterRestore) Text(stringResource(R.string.guard_reopen), style = Body, color = Muted)
                    BottomActions(stringResource(when {
                        prefs.appLock -> R.string.guard_unlock
                        failed -> R.string.retry
                        else -> R.string.guard_manual
                    }), { if (prefs.appLock) access.request { open() } else open() })
                }
            }
        }
    }
}
