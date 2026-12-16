package dev.serverlauncher.ui.screens

import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.input.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.pasteText
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import dev.serverlauncher.R
import dev.serverlauncher.data.accountEndpoint
import dev.serverlauncher.data.reviewedUtf8Size
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.HostConfig
import uniffi.server_launcher_core.Session
import uniffi.server_launcher_core.TerminalKey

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
        current() && dialogView?.hasWindowFocus() == true && lifecycle.currentState == Lifecycle.State.RESUMED &&
            (navigation == null || entry != null && navigation.currentBackStackEntry === entry)
    } }
    val draft = remember(run) { TextFieldState() }
    val leave = { run.retire(); draft.forgetSecret(); dismiss() }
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
        dismissOnClickOutside = false,usePlatformDefaultWidth = false,securePolicy = SecureFlagPolicy.SecureOn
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
                draft.forgetSecret()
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
                    ) else if (run.phase == TerminalPhase.Open) TerminalInput(run,draft,focused)
                }) {
                if (reviewing) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionHeader(s(R.string.fingerprint))
                    Text(account,color = Ink,style = Mono)
                    Text(pin.chunked(26).joinToString("\n"),color = Ink,style = Mono)
                    Text(s(R.string.terminal_review),color = Muted,style = Body)
                } else {
                    val rows by remember(run) { derivedStateOf { terminalRows(run.output) } }
                    LazyColumn(Modifier.fillMaxSize(),reverseLayout = true) {
                        if (run.notice != 0) item { Text(s(run.notice),color = Muted,style = Body) }
                        items(rows.asReversed(),key = { it.key }) { row ->
                            Text(remember(row) { row.display() },color = Ink,style = Mono)
                        }
                    }
                }
            }
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun TerminalInput(run: SshTerminalRun, draft: TextFieldState, focused: Boolean) {
    val ready = focused && !run.sending
    val label = s(R.string.terminal_text)
    val valid = draft.text.toString().reviewedUtf8Size() in 1..1024
    val platform = LocalClipboard.current
    // Secure fields already omit copy/cut; also refuse payload reads and writes
    // from the editor's paste shortcuts and context actions.
    val isolatedClipboard = remember(platform) { object : Clipboard by platform {
        override suspend fun getClipEntry(): ClipEntry? = null
        override suspend fun setClipEntry(clipEntry: ClipEntry?) = Unit
    } }
    Row(Modifier.onPreviewKeyEvent { it.nativeKeyEvent.isPasteShortcut() },
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        CompositionLocalProvider(LocalClipboard provides isolatedClipboard) {
            BasicSecureTextField(draft,Modifier.weight(1f).heightIn(min = 48.dp).padding(8.dp)
                .semantics { contentDescription = label; pasteText { false } }.filterTextContextMenuComponents { false },
                enabled = ready,inputTransformation = InputTransformation.maxLength(1024),
                textObfuscationMode = TextObfuscationMode.Visible,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password,autoCorrectEnabled = false),
                textStyle = Mono.copy(color = Ink),cursorBrush = SolidColor(Accent),
                decorator = { input -> Box {
                    if (draft.text.isEmpty()) Text(label,style = Mono,color = Dim)
                    input()
                } })
        }
        TextButton({
            if (run.text(draft.text.toString())) draft.forgetSecret()
        },enabled = ready && valid) { Text(s(R.string.terminal_send)) }
    }
    if (draft.text.isNotEmpty() && !valid) Text(s(R.string.terminal_invalid),style = Small,color = Orange)
    Row(Modifier.fillMaxWidth()) {
        TextButton({ run.key(TerminalKey.ENTER) },Modifier.weight(1f),ready) { Text(s(R.string.terminal_enter)) }
        TextButton({ run.key(TerminalKey.ERASE) },Modifier.weight(1f),ready) { Text(s(R.string.terminal_erase)) }
        TextButton({ run.key(TerminalKey.INTERRUPT) },Modifier.weight(1f),ready) { Text(s(R.string.terminal_interrupt)) }
    }
}

private fun KeyEvent.isPasteShortcut(): Boolean {
    val meta = KeyEvent.normalizeMetaState(metaState)
    return when (keyCode) {
        KeyEvent.KEYCODE_PASTE -> true
        KeyEvent.KEYCODE_V -> meta and (KeyEvent.META_CTRL_ON or KeyEvent.META_META_ON) != 0
        KeyEvent.KEYCODE_INSERT -> meta and KeyEvent.META_SHIFT_ON != 0
        else -> false
    }
}
