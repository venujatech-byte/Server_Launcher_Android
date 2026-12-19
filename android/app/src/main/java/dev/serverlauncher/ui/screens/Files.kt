package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.hasVerifiedRoute
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.nav.Page
import dev.serverlauncher.ui.theme.*

@Composable
fun Files(
    a: Actions, name: String, reconnect: @Composable (Actions) -> Unit = { FrameReconnect(it) },
    startOnPhone: Boolean = false,
) = key(a.workspace,startOnPhone) {
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val owner = LocalLifecycleOwner.current
    val lifecycle = owner.lifecycle
    val activityLifecycle = (LocalActivity.current as? LifecycleOwner)?.lifecycle
    val entry = owner as? NavBackStackEntry
    val navigation = LocalPickerNavigation.current
    val latest by rememberUpdatedState(a)
    val route = FileScope.current(a)
    fun sameVisit() = navigation == null || entry != null && navigation.currentBackStackEntry === entry
    fun sameRouteVisit() = latest.connection === a.connection && FileScope.current(latest) == route &&
        !latest.covered && !latest.preview && sameVisit()
    val state = remember(a.connection,route,lifecycle,activityLifecycle,navigation,entry,startOnPhone) {
        FileWorkspace(a, scope, resolver, startOnPhone, transferVisible = {
            sameRouteVisit() && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                activityLifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
        }) {
            sameRouteVisit() && lifecycle.currentState == Lifecycle.State.RESUMED &&
                (activityLifecycle == null || activityLifecycle.currentState == Lifecycle.State.RESUMED)
        }
    }
    DisposableEffect(state,lifecycle,navigation,entry) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    state.clearFileClipboard()
                    state.clearPreview()
                    state.clearDocumentReviews()
                }
                Lifecycle.Event.ON_STOP -> state.onStop(sameVisit() && !latest.covered)
                else -> Unit
            }
        }
        val destination = NavController.OnDestinationChangedListener { controller, _, _ ->
            if (controller.currentBackStackEntry !== entry) {
                state.clearPreview()
                state.clearDocumentReviews()
                state.clearFolderReturn()
            }
        }
        lifecycle.addObserver(observer)
        if (entry != null) navigation?.addOnDestinationChangedListener(destination)
        onDispose {
            if (entry != null) navigation?.removeOnDestinationChangedListener(destination)
            lifecycle.removeObserver(observer)
            state.dispose()
        }
    }

    val pick = rememberFilePicker(a,state)
    val upload: () -> Unit = {
        latest.verifiedSession?.let(state::displayedDirectory)?.let { pick(FileChoice.Upload(it.path)) }
    }
    val download: (ReviewedFile) -> Unit = { pick(FileChoice.Download(it)) }
    val session = a.verifiedSession?.takeUnless { a.covered || a.preview }
    val shownTab = state.tab
    val shownGrant = state.phone
    val choosing by rememberUpdatedState(pick.choosing)
    val remoteBack = session != null && shownTab == 0
    val phoneBack = shownGrant != null && shownTab == 1
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val view = LocalView.current
    fun canGoBack() = sameVisit() && latest.connection === a.connection && FileScope.current(latest) == route &&
        !latest.covered && !choosing && state.tab == shownTab && lifecycle.currentState == Lifecycle.State.RESUMED &&
        view.isAttachedToWindow && view.hasWindowFocus() &&
        (!remoteBack || latest.verifiedSession === session) && (!phoneBack || state.phone === shownGrant)
    fun leave() { if (canGoBack()) latest.back() }
    // Register the destination fallback before the current pane's overlay, selection and history
    // handlers so Android Back and the header share the same dispatch order.
    BackHandler(enabled = remoteBack || phoneBack,onBack = ::leave)
    fun headerBack() {
        if (!canGoBack()) return
        if ((remoteBack || phoneBack) && dispatcher?.hasEnabledCallbacks() == true) dispatcher.onBackPressed()
        else leave()
    }
    val vault by VaultLease.owners.state.collectAsState()
    LaunchedEffect(state,session,vault,state.uploadReview,state.downloadReview) {
        if (!VaultLease.current(vault.id)) state.clearFolderReturn()
        state.bindDocumentReview()
    }
    if (session != null) key(session) {
        state.downloadReview?.takeIf { state.showsDocumentReview(it,session) }?.let {
            key(it) { ReviewDownload(state, state.endpoint ?: name, it, session) }
        }
        state.uploadReview?.takeIf { state.showsDocumentReview(it,session) }?.let {
            key(it) { UploadReview(state, state.endpoint ?: name, it, session) }
        }
    }
    val host = a.connection?.host
    val config = host?.config
    val subtitle = if (state.tab == 1) s(R.string.phone)
        else if (state.endpoint != null) s(R.string.file_workspace,name) else name
    val task = state.transfer
    val activeTransfers = state.waiting.size + if (task == null) 0 else 1
    ScreenScaffold(s(R.string.files),subtitle,::headerBack,scroll = false,flushBottom = true,actions = {
        if (state.tab != 2 && task != null) FileExplorerTransfer(task) { state.tab = 2 }
    }) {
        FileExplorerTabs(state.tab,activeTransfers) { state.tab = it }
        Spacer(Modifier.height(14.dp))
        if (state.error != 0) Text(s(state.error),Modifier.padding(8.dp),style = Body,color = Red)
        val notice = state.notice
        if (notice != 0) Text(s(notice),Modifier.padding(8.dp),style = Body,
            color = if (notice == R.string.file_change_unconfirmed) Orange else Muted)
        if (state.busy && (state.tab != 2 || state.transfer == null)) {
            SectionHeader(s(R.string.file_busy),s(R.string.cancel_run),state::cancel)
        }
        val pending = pick.cancelLogin != null || state.uploadReview != null || state.downloadReview != null
        if (session == null && !a.preview && config != null &&
            (pending || state.tab == 0) && hasVerifiedRoute(config.strict, config.address, host.info?.fingerprint)) {
            reconnect(a)
            if (pending) TextButton({ pick.cancelLogin?.invoke(); state.clearDocumentReviews() }) {
                Text(s(R.string.cancel_run))
            }
            return@ScreenScaffold
        }
        when (state.tab) {
            0 -> when {
                config == null || a.preview -> BottomActions(s(R.string.select_linux),a.panel,icon = R.drawable.ic_server)
                !hasVerifiedRoute(config.strict, config.address, host.info?.fingerprint) -> {
                    InfoBanner(Tone.Warn,s(R.string.trust_needed),s(R.string.file_verify))
                    Spacer(Modifier.height(16.dp))
                    BottomActions(s(R.string.verify_host),{ a.go(Page.Overview) })
                }
                session == null -> Unit
                else -> RemoteFiles(state,session,config.directory,upload,download)
            }
            1 -> PhoneFiles(state,a.preview,session,pick.choosing,upload,{ pick(FileChoice.Folder) },{ a.go(Page.Devices) })
            else -> Transfers(state)
        }
    }
}
