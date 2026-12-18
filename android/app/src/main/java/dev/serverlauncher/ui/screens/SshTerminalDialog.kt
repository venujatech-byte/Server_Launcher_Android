package dev.serverlauncher.ui.screens

import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import dev.serverlauncher.R
import dev.serverlauncher.data.accountEndpoint
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.Session

@Composable
internal fun SshTerminalRow(a: Actions) {
    if (a.preview || a.covered) return
    val route = a.connection ?: return
    val host = route.host
    val config = host.config?.copy() ?: return
    val pin = host.info?.fingerprint ?: return
    val session = a.verifiedSession ?: return
    val current by rememberUpdatedState(a)
    var show by remember(route,session,config,pin) { mutableStateOf(false) }
    fun sameOwner() = !current.preview && !current.covered && current.workspace == host.id &&
        current.connection === route && host.config == config && host.info?.fingerprint == pin &&
        route.liveSession === session
    Rows {
        ListRow(R.drawable.ic_terminal,s(R.string.terminal_interactive),s(R.string.terminal_interactive_hint),
            Tone.Aqua,{ if (sameOwner()) show = true })
    }
    if (show) SshTerminalDialog(config,pin,session,::sameOwner) { show = false }
}

@Composable
private fun SshTerminalDialog(config: HostConfig, pin: String, session: Session, sameOwner: () -> Boolean, dismiss: () -> Unit) {
    SecureWindow()
    val owner = LocalLifecycleOwner.current
    val lifecycle = owner.lifecycle
    val entry = owner as? NavBackStackEntry
    val navigation = LocalPickerNavigation.current
    val current by rememberUpdatedState(sameOwner)
    val scope = rememberCoroutineScope()
    var dialogView by remember { mutableStateOf<View?>(null) }
    val run = remember(scope,session,entry,navigation) { SshTerminalRun(scope,session) {
        val view = dialogView
        current() && view != null && view.isAttachedToWindow && view.hasWindowFocus() &&
            lifecycle.currentState == Lifecycle.State.RESUMED &&
            (navigation == null || entry != null && navigation.currentBackStackEntry === entry)
    } }
    val leave = { run.retire(); dismiss() }
    val close by rememberUpdatedState(leave)
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { close() }
    LaunchedEffect(run.phase) { if (run.phase == TerminalPhase.Retired) close() }
    if (navigation != null && entry != null) DisposableEffect(navigation,entry,run) {
        val listen = NavController.OnDestinationChangedListener { controller, _, _ ->
            if (controller.currentBackStackEntry !== entry) close()
        }
        navigation.addOnDestinationChangedListener(listen)
        onDispose { navigation.removeOnDestinationChangedListener(listen) }
    }

    Dialog(onDismissRequest = leave,properties = DialogProperties(
        dismissOnClickOutside = false,usePlatformDefaultWidth = false,securePolicy = protectedDialogPolicy
    )) {
        val view = LocalView.current
        var focused by remember(view) { mutableStateOf(view.hasWindowFocus()) }
        DisposableEffect(view,run) {
            dialogView = view
            var sawFocus = view.hasWindowFocus()
            focused = sawFocus
            val tree = view.viewTreeObserver
            val listen = ViewTreeObserver.OnWindowFocusChangeListener { focus ->
                focused = focus
                if (focus) sawFocus = true else if (sawFocus || run.phase != TerminalPhase.Review) close()
            }
            tree.addOnWindowFocusChangeListener(listen)
            onDispose {
                if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listen)
                dialogView = null
                run.retire()
            }
        }
        val reviewing = run.phase == TerminalPhase.Review || run.phase == TerminalPhase.Opening
        val account = accountEndpoint(config.address,config.port.toInt(),config.user)
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            ScreenScaffold(s(R.string.terminal_interactive),account,leave,
                trailing = {
                    if (reviewing) TextButton(leave) { Text(s(R.string.terminal_close)) }
                    else Row {
                        val canClear = focused && run.output.isNotEmpty()
                        IconButton(run::clearOutput,enabled = canClear) {
                            Glyph(R.drawable.ic_eraser,if (canClear) Ink else Dim,
                                description = s(R.string.terminal_clear_output))
                        }
                        IconButton(leave) { Glyph(R.drawable.ic_x,Ink,description = s(R.string.terminal_close)) }
                    }
                },scroll = false,actions = {
                    if (reviewing) BottomActions(
                        s(if (run.phase == TerminalPhase.Opening) R.string.terminal_opening else R.string.terminal_open),
                        { if (current()) run.open() else close() },
                        icon = R.drawable.ic_terminal,enabled = focused && run.phase == TerminalPhase.Review
                    ) else if (run.phase == TerminalPhase.Open) TerminalInput(run,focused)
                }) {
                if (reviewing) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionHeader(s(R.string.fingerprint))
                    Text(account,color = Ink,style = Mono)
                    Text(pin.chunked(26).joinToString("\n"),color = Ink,style = Mono)
                    Text(s(R.string.terminal_review),color = Muted,style = Body)
                } else {
                    TerminalOutput(run,focused)
                }
            }
        }
    }
}


/** Local scrollback only; returning to the tail never types or sends a remote command. */
@Composable
private fun TerminalOutput(run: SshTerminalRun, focused: Boolean) {
    val rows by remember(run) { derivedStateOf { terminalRows(run.output) } }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val away by remember(list) {
        derivedStateOf { list.firstVisibleItemIndex != 0 || list.firstVisibleItemScrollOffset != 0 }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().background(SurfaceColor).testTag("ssh-terminal-output"),
            state = list, reverseLayout = true,
            contentPadding = PaddingValues(horizontal = 10.dp,vertical = 8.dp)) {
            if (run.notice != 0) item { Text(s(run.notice),color = Muted,style = Body) }
            else if (rows.isEmpty()) item { Text(s(R.string.terminal_waiting),color = Muted,style = Body) }
            items(rows.asReversed(),key = { it.key }) { row ->
                Text(remember(row) { row.display() },color = Ink,style = Mono)
            }
        }
        if (focused && away && rows.isNotEmpty()) TextButton(
            { scope.launch { list.scrollToItem(0) } },
            Modifier.align(Alignment.BottomEnd).padding(8.dp).background(SurfaceColor),
        ) { Text(s(R.string.terminal_latest)) }
    }
}
