package dev.serverlauncher.ui.screens

import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.VaultOwners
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
    val vault by VaultLease.owners.state.collectAsState()
    if (vault.phase != VaultOwners.Phase.Open) return
    val ticket = vault.id
    val current by rememberUpdatedState(a)
    var show by remember(route,session,config,pin,ticket) { mutableStateOf(false) }
    fun sameOwner() = VaultLease.current(ticket) && !current.preview && !current.covered &&
        current.workspace == host.id && current.connection === route && host.config == config &&
        host.info?.fingerprint == pin && route.liveSession === session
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
    val deck = remember(scope,session,entry,navigation) { SshTerminalDeck(scope,session) {
        val view = dialogView
        current() && view != null && view.isAttachedToWindow && view.hasWindowFocus() &&
            lifecycle.currentState == Lifecycle.State.RESUMED &&
            (navigation == null || entry != null && navigation.currentBackStackEntry === entry)
    } }
    val leave = { deck.retire(); dismiss() }
    val close by rememberUpdatedState(leave)
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { close() }
    if (navigation != null && entry != null) DisposableEffect(navigation,entry,deck) {
        val listen = NavController.OnDestinationChangedListener { controller, _, _ ->
            if (controller.currentBackStackEntry !== entry) close()
        }
        navigation.addOnDestinationChangedListener(listen)
        onDispose { navigation.removeOnDestinationChangedListener(listen) }
    }

    Dialog(onDismissRequest = { deck.sessionView?.let(deck::hideSessions) ?: leave() },properties = DialogProperties(
        dismissOnClickOutside = false,usePlatformDefaultWidth = false,securePolicy = protectedDialogPolicy
    )) {
        val view = LocalView.current
        var focused by remember(view) { mutableStateOf(view.hasWindowFocus()) }
        DisposableEffect(view,deck) {
            dialogView = view
            var sawFocus = view.hasWindowFocus()
            focused = sawFocus
            val tree = view.viewTreeObserver
            val listen = ViewTreeObserver.OnWindowFocusChangeListener { focus ->
                focused = focus
                if (focus) sawFocus = true else if (sawFocus) close()
            }
            tree.addOnWindowFocusChangeListener(listen)
            onDispose {
                if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listen)
                dialogView = null
                deck.retire()
            }
        }
        val tab = deck.active ?: return@Dialog
        val run = tab.run
        val editor = remember(tab) { TerminalEditorHandle() }
        var switchBlocked by remember(tab) { mutableStateOf(false) }
        LaunchedEffect(run.phase) { if (run.phase == TerminalPhase.Retired) close() }
        val reviewing = run.phase == TerminalPhase.Review || run.phase == TerminalPhase.Opening
        val account = accountEndpoint(config.address,config.port.toInt(),config.user)
        fun switch(change: () -> Unit) {
            if (!focused || !current()) return
            switchBlocked = run.phase == TerminalPhase.Open && (run.inputPending() || editor.view?.canSwitchTab() == false)
            if (!switchBlocked) change()
        }
        Box(Modifier.fillMaxSize().background(Background).safeDrawingPadding().imePadding(),
            contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 840.dp).fillMaxSize().padding(horizontal = 12.dp)) {
                val visit = deck.sessionView
                if (visit != null) {
                    SshTerminalSessions(deck,visit,focused,account)
                } else {
                    SshTerminalToolbar(config.name,focused,deck.hasRoom,!reviewing,run.output.isNotEmpty(),
                        { switch(deck::showSessions) },{ switch(deck::add) },run::clearOutput,leave)
                    SshTerminalTabStrip(deck,focused,{ next ->
                        if (next !== tab) switch { deck.select(next) }
                    },{ closed ->
                        deck.remove(closed)
                        if (deck.active == null) leave()
                    })
                    if (switchBlocked) Text(s(R.string.terminal_tab_pending),style = Small,color = Orange)
                    Box(Modifier.fillMaxWidth().weight(1f).padding(top = 4.dp)) {
                        if (reviewing) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SectionHeader(s(R.string.fingerprint))
                            Text(account,color = Ink,style = Mono)
                            Text(pin.chunked(26).joinToString("\n"),color = Ink,style = Mono)
                            Text(s(R.string.terminal_review),color = Muted,style = Body)
                        } else key(tab) {
                            TerminalOutput(run,tab.scroll,focused,editor)
                        }
                    }
                    if (reviewing) BottomActions(
                        s(if (run.phase == TerminalPhase.Opening) R.string.terminal_opening else R.string.terminal_open),
                        { if (current()) run.open() else close() },
                        icon = R.drawable.ic_terminal,enabled = focused && run.phase == TerminalPhase.Review
                    ) else if (run.phase == TerminalPhase.Open) key(tab) { TerminalInput(run,focused,editor) }
                }
            }
        }
    }
}

/** Taps focus the live shell's IME; only host display packets populate these rows. */
@Composable
private fun TerminalOutput(run: SshTerminalRun, list: LazyListState, focused: Boolean, editor: TerminalEditorHandle) {
    val rows by remember(run) { derivedStateOf { terminalRows(run.output) } }
    val scope = rememberCoroutineScope()
    val away by remember(list) {
        derivedStateOf { list.firstVisibleItemIndex != 0 || list.firstVisibleItemScrollOffset != 0 }
    }
    val live = run.phase == TerminalPhase.Open
    fun activate(): Boolean {
        if (editor.view?.activate() != true) return false
        if (away) scope.launch { list.scrollToItem(0) }
        return true
    }
    val tapLabel = s(R.string.terminal_keyboard)
    val interaction = if (live && focused) Modifier
        .pointerInput(editor) {
            // Observe a short tap without consuming anything needed by the scrollable list.
            awaitEachGesture {
                val down = awaitFirstDown()
                val up = waitForUpOrCancellation()
                if (up != null && up.id == down.id &&
                    up.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis &&
                    (up.position - down.position).getDistance() <= viewConfiguration.touchSlop) activate()
            }
        }
        .semantics { onClick(label = tapLabel, action = ::activate) }
    else Modifier
    Box(Modifier.fillMaxSize()) {
        if (live) TerminalInputBridge(run,focused,editor,Modifier.matchParentSize())
        LazyColumn(Modifier.fillMaxSize().background(Inset).testTag("ssh-terminal-output").then(interaction),
            state = list, reverseLayout = true, verticalArrangement = Arrangement.Top,
            contentPadding = PaddingValues(start = 10.dp,top = 8.dp,end = 10.dp,bottom = 7.dp)) {
            // Keep the live tail at a stable key; scrolled readers still anchor to their actual row.
            item(key = "terminal-tail") {
                Column {
                    if (run.notice != 0) Text(s(run.notice),color = Muted,style = Body)
                    else if (rows.isEmpty()) Text(s(R.string.terminal_waiting),color = Muted,style = Body)
                    Spacer(Modifier.height(1.dp))
                }
            }
            items(rows.asReversed(),key = { it.key }) { row ->
                Text(remember(row) {
                    val rendered = row.render()
                    buildAnnotatedString {
                        append(rendered.text)
                        for (range in rendered.colors) addStyle(
                            SpanStyle(color = terminalForegrounds[range.palette - 1]),range.start,range.end,
                        )
                    }
                },color = Ink,style = Mono)
            }
        }
        if (focused && away && rows.isNotEmpty()) TextButton(
            { scope.launch { list.scrollToItem(0) } },
            Modifier.align(Alignment.BottomEnd).padding(8.dp).background(Inset),
        ) { Text(s(R.string.terminal_latest)) }
    }
}


// A fixed dark-terminal foreground palette. ANSI “black” is deliberately visible.
private val terminalForegrounds = listOf(
    Color(0xff9aa2b3),Color(0xffef8896),Color(0xff8ecda0),Color(0xffe5c179),
    Color(0xff8ab4ff),Color(0xffd8a3eb),Color(0xff85cdd6),Color(0xffcfd6e4),
    Color(0xffabb5c8),Color(0xffffaab9),Color(0xffa9e6b7),Color(0xffffdb93),
    Color(0xffa9c8ff),Color(0xffeabcf6),Color(0xffa3e9f0),Color(0xfff1f4fc),
)
