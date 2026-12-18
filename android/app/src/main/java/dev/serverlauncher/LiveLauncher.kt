package dev.serverlauncher

import android.os.SystemClock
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
import dev.serverlauncher.ui.screens.VaultUnlock
import dev.serverlauncher.ui.nav.rememberLauncherPreferences
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import uniffi.server_launcher_core.Workspaces

@Composable
fun LiveLauncher() {
    // Do not reuse another window's cached lock preference or its pending device prompt.
    val lease = VaultLease.owners.state.collectAsState().value
    val prefs = key(lease.id) { rememberLauncherPreferences() }
    var startup by remember { mutableStateOf(true) }
    val app = LocalContext.current.applicationContext
    val activity = LocalActivity.current as MainActivity
    val state = rememberSaveableStateHolder()
    var ticket by remember { mutableLongStateOf(0L) }
    var factorPrompt by remember { mutableStateOf(false) }
    var initial by remember { mutableStateOf<Workspaces?>(null) }
    var failed by remember { mutableStateOf(false) }
    var afterRestore by remember { mutableStateOf(false) }
    var unlockedAt by remember { mutableLongStateOf(0L) }

    fun open() {
        if (ticket != 0L || lease.phase != VaultOwners.Phase.Free) return
        failed = false
        ticket = VaultLease.owners.claim(lease)
        unlockedAt = SystemClock.elapsedRealtime()
    }

    fun retire(restored: Boolean = false, reusable: Boolean = true) {
        if (ticket != 0L) VaultLease.retire(ticket, reusable)
        initial = null
        factorPrompt = false
        failed = false
        ticket = 0L
        if (restored || !reusable) state.removeState("workspace")
        if (restored) afterRestore = true
    }

    val access = key(lease.id) { rememberDeviceAccess { if (prefs.requiresLock) retire() } }
    if (prefs.blockScreenshots || factorPrompt ||
        (prefs.requiresLock && (initial == null || !VaultLease.current(ticket))) ||
        lease.phase == VaultOwners.Phase.Unavailable) SecureWindow()

    DisposableEffect(activity, prefs) {
        val observer = LifecycleEventObserver { _, event ->
            if (prefs.requiresLock) {
                if (event == Lifecycle.Event.ON_STOP && !access.challenge.holdForPrompt()) retire()
                if (event == Lifecycle.Event.ON_RESUME && access.challenge.expiredAfterStop) retire()
            }
        }
        activity.lifecycle.addObserver(observer)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            if (ticket != 0L) VaultLease.retire(ticket)
        }
    }
    LaunchedEffect(lease) {
        if (lease.phase == VaultOwners.Phase.Unavailable) state.removeState("workspace")
        if (startup && lease.phase != VaultOwners.Phase.Closing) {
            startup = false
            if (!prefs.appLock && lease.phase == VaultOwners.Phase.Free) open()
        }
    }
    LaunchedEffect(ticket, prefs.requiresLock, prefs.idleMinutes) {
        if (!prefs.requiresLock || ticket == 0L) return@LaunchedEffect
        while (true) {
            val now = SystemClock.elapsedRealtime()
            if (!access.challenge.current && (access.challenge.expiredAfterStop
                    || idleExpired(now, maxOf(activity.lastInteraction, unlockedAt), prefs.idleMinutes)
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
            // Only native format detection can choose the unlock path. Any read error
            // is a storage failure, not permission to create or open a legacy vault.
            val requiresFactor = protectionEnabled(app)
            if (ticket != opening || !VaultLease.current(opening)) return@LaunchedEffect
            prefs.vaultPassword = requiresFactor
            if (requiresFactor) {
                factorPrompt = true
                return@LaunchedEffect
            }
            withContext(Dispatchers.IO) { VaultLease.open(app, opening) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: LinkageError) {
            if (ticket == opening && VaultLease.current(opening)) retire(reusable = false)
            return@LaunchedEffect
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
        }
    }
    LaunchedEffect(initial, ticket) {
        if (initial != null && VaultLease.current(ticket)) maybeCreateDeviceBackup(app)
    }
    CompositionLocalProvider(LocalAccess provides access) {
        val data = initial
        val current = ticket
        if (data != null && VaultLease.current(current)) {
            state.SaveableStateProvider("workspace") {
                Shell(emptyList(), linked = false, initial = data, preferences = prefs,
                    lock = { if (VaultLease.current(current)) { state.removeState("workspace"); retire() } },
                    restored = { if (VaultLease.current(current)) retire(restored = true) })
            }
        } else if (factorPrompt && VaultLease.current(current)) LauncherTheme(prefs.appearance) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                VaultUnlock({ opened ->
                    if (ticket == current && VaultLease.current(current)) {
                        unlockedAt = SystemClock.elapsedRealtime()
                        initial = opened
                        factorPrompt = false
                        afterRestore = false
                    }
                }, current)
            }
        } else LauncherTheme(prefs.appearance) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                Arrangement.spacedBy(20.dp)) {
                Text(stringResource(R.string.app_name), style = Title)
                if (lease.phase == VaultOwners.Phase.Unavailable) {
                    Text(stringResource(R.string.startup_component_unavailable), color = Red, style = Body)
                    BottomActions(stringResource(R.string.screenshot_report_open),
                        { activity.openScreenshotReport(startupUnavailable = true) }, icon = R.drawable.ic_file_text)
                } else if (ticket != 0L || lease.phase == VaultOwners.Phase.Closing) {
                    Text(stringResource(R.string.guard_busy), color = Muted, style = Body)
                } else if (lease.phase == VaultOwners.Phase.Open) {
                    Text(stringResource(R.string.guard_other_window), color = Muted, style = Body)
                } else {
                    if (failed) Text(stringResource(R.string.storage_error), style = Body, color = Red)
                    if (prefs.vaultPassword) Text(stringResource(R.string.secret_resubmit), style = Body, color = Muted)
                    else if (prefs.appLock) InfoBanner(Tone.Info, stringResource(R.string.guard_locked),
                        stringResource(R.string.guard_locked_detail), R.drawable.ic_lock)
                    else if (afterRestore) Text(stringResource(R.string.guard_reopen), style = Body, color = Muted)
                    BottomActions(stringResource(when {
                        prefs.vaultPassword -> R.string.secret_reopen
                        prefs.appLock -> R.string.guard_unlock
                        failed -> R.string.retry
                        else -> R.string.guard_manual
                    }), { if (prefs.appLock && !prefs.vaultPassword) access.request { open() } else open() })
                }
            }
        }
    }
}
