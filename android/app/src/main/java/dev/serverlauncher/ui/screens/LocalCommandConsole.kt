package dev.serverlauncher.ui.screens

import android.view.KeyEvent
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.input.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.pasteText
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// A synthetic entry test may intercept the runner, never the route, manifest or review gates.
internal val LocalLocalConsoleRunner = staticCompositionLocalOf<(suspend (String) -> ShellResult)?> { null }

private class LocalLine(val text: String)

@Composable
internal fun LocalCommandConsoleRow(a: Actions) {
    val app = LocalContext.current.applicationContext
    val supported = remember(app) { app.supportsLocalConsole() }
    val lease by VaultLease.owners.state.collectAsState()
    if (lease.phase != VaultOwners.Phase.Open) return
    val ticket = lease.id
    val owner = LocalLifecycleOwner.current
    val entry = owner as? NavBackStackEntry
    val navigation = LocalPickerNavigation.current
    val current by rememberUpdatedState(a)
    var dialog by remember(owner,ticket) { mutableStateOf<Any?>(null) }
    fun samePhone() = current.workspace == "phone" && current.connection == null &&
        !current.preview && !current.covered && VaultLease.current(ticket) &&
        (navigation == null || entry != null && navigation.currentBackStackEntry === entry)
    fun visible() = samePhone() && owner.lifecycle.currentState == Lifecycle.State.RESUMED

    ListRow(R.drawable.ic_terminal,s(R.string.local_console_title),
        s(if (supported) R.string.local_console_subtitle else R.string.local_console_unavailable),
        onClick = if (supported) ({ if (dialog == null && visible()) dialog = Any() }) else null)
    val token = dialog ?: return
    if (!samePhone()) {
        LaunchedEffect(token) { if (dialog === token) dialog = null }
        return
    }
    val fake = LocalLocalConsoleRunner.current
    val runner: suspend (String, () -> Boolean) -> ShellResult = { line, eligible ->
        if (fake == null) app.runLocalConsole(line,eligible) else fake(line)
    }
    LocalCommandConsole(entry,navigation,{ dialog === token && visible() },runner) {
        if (dialog === token) dialog = null
    }
}

@Composable
private fun LocalCommandConsole(
    entry: NavBackStackEntry?, navigation: NavController?, active: () -> Boolean,
    run: suspend (String, () -> Boolean) -> ShellResult, dismiss: () -> Unit,
) {
    val current by rememberUpdatedState(active)
    val scope = rememberCoroutineScope()
    val draft = remember { TextFieldState() }
    var review by remember { mutableStateOf<LocalLine?>(null) }
    var result by remember { mutableStateOf<ShellResult?>(null) }
    var task by remember { mutableStateOf<Job?>(null) }
    var retired by remember { mutableStateOf(false) }
    fun retire() {
        if (retired) return
        retired = true
        task?.cancel()
        task = null
        review = null
        result = null
        draft.forgetSecret()
    }
    val leave = { retire(); dismiss() }
    val close by rememberUpdatedState(leave)
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { close() }
    DisposableEffect(Unit) { onDispose { retire() } }
    if (navigation != null && entry != null) DisposableEffect(navigation,entry) {
        val listen = NavController.OnDestinationChangedListener { controller, _, _ ->
            if (controller.currentBackStackEntry !== entry) close()
        }
        navigation.addOnDestinationChangedListener(listen)
        onDispose { navigation.removeOnDestinationChangedListener(listen) }
    }

    fun dismissDialog() { if (review != null) review = null else leave() }
    Dialog(onDismissRequest = ::dismissDialog,properties = DialogProperties(
        dismissOnClickOutside = false,usePlatformDefaultWidth = false,securePolicy = protectedDialogPolicy
    )) {
        val view = LocalView.current
        val keyboard = LocalSoftwareKeyboardController.current
        val focus = LocalFocusManager.current
        var focused by remember(view) { mutableStateOf(view.hasWindowFocus()) }
        DisposableEffect(view) {
            var sawFocus = view.hasWindowFocus()
            focused = sawFocus
            val tree = view.viewTreeObserver
            val listen = ViewTreeObserver.OnWindowFocusChangeListener { focus ->
                focused = focus
                if (focus) sawFocus = true else if (sawFocus) close()
            }
            tree.addOnWindowFocusChangeListener(listen)
            onDispose { if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listen) }
        }
        fun eligible() = !retired && current() && view.isAttachedToWindow && view.hasWindowFocus()
        fun chooseDiagnostic(tool: ConsoleTool) {
            if (!eligible() || review != null || task != null) return
            draft.forgetSecret()
            draft.setTextAndPlaceCursorAtEnd(tool.line)
        }
        fun stop(waiting: Job) {
            if (!eligible() || task !== waiting) return
            task = null
            waiting.cancel()
            result = ShellResult(ShellState.Stopped)
        }
        fun submit(approved: LocalLine) {
            if (!eligible() || review !== approved || task != null ||
                draft.text.toString() != approved.text || !validLocalConsoleCommand(approved.text)) return
            review = null
            result = null
            draft.forgetSecret()
            val executing = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    if (!eligible()) return@launch
                    val answer = try { run(approved.text,::eligible) }
                    catch (e: CancellationException) { throw e }
                    catch (_: RuntimeException) { ShellResult(ShellState.Unavailable) }
                    if (isActive && task === coroutineContext[Job] && eligible())
                        result = answer.takeIf { it.text.length <= SHELL_LIMIT + 64 }
                            ?: ShellResult(ShellState.ToolFailed)
                } finally {
                    if (task === coroutineContext[Job]) task = null
                }
            }
            task = executing
            executing.start()
        }

        val reviewed = review
        val waiting = task
        val running = waiting != null
        val valid = validLocalConsoleCommand(draft.text.toString())
        // Keep review and editor in the same Android window; do not lose focus to our own confirmation.
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            ScreenScaffold(s(if (reviewed == null) R.string.local_console_title else R.string.local_console_review),
                s(R.string.phone),::dismissDialog,scroll = false,actions = {
                    if (reviewed != null) key(reviewed) {
                        val enabled = focused && current() && !running
                        val (approve,cancel) = reviewActions(reviewed,enabled,
                            { if (review === reviewed) review = null }) { submit(reviewed) }
                        BottomActions(s(R.string.once),approve,s(R.string.cancel_run),cancel,enabled = enabled)
                    } else {
                        if (!running) {
                            LocalConsoleInput(draft,focused)
                            if (!valid && draft.text.isNotEmpty())
                                Text(s(R.string.local_console_invalid),style = Small,color = Orange)
                        }
                        // A queued action from a prior run must never stop the next job.
                        key(waiting) {
                            BottomActions(s(if (running) R.string.local_console_running else R.string.review),{
                                val value = draft.text.toString()
                                if (eligible() && review == null && task == null && validLocalConsoleCommand(value)) {
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    review = LocalLine(value)
                                }
                            },s(if (running) R.string.local_console_stop else R.string.local_console_close),
                                if (waiting != null) ({ stop(waiting) }) else leave,
                                enabled = focused && valid && !running)
                        }
                    }
                }) {
                val outcome = result
                val chunks = remember(outcome) { outputChunks(outcome?.text.orEmpty()) }
                val list = remember(reviewed,outcome) { LazyListState() }
                LazyColumn(Modifier.fillMaxSize(),state = list,verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (reviewed != null) item {
                        Text(reviewed.text,style = Mono,color = Ink,modifier = Modifier.fillMaxWidth())
                    } else if (running) item {
                        Text(s(R.string.local_console_waiting),style = Body,color = Ink,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    } else if (outcome != null) {
                        item {
                            SectionHeader(s(R.string.local_console_output),s(R.string.local_console_clear)) {
                                if (eligible() && task == null && result === outcome) result = null
                            }
                            LocalConsoleStatus(outcome)
                        }
                        itemsIndexed(chunks) { index, chunk ->
                            Text(readableOutput(if (index == chunks.lastIndex) chunk else chunk.removeSuffix("\n")),
                                style = Mono,color = Ink,modifier = Modifier.fillMaxWidth())
                        }
                    }
                    if (reviewed == null && !running && focused && current()) item {
                        SectionHeader(s(R.string.local_console_diagnostics))
                        Rows {
                            ListRow(R.drawable.ic_arrow_right_left,s(R.string.local_console_pipe),
                                s(R.string.local_console_pipe_hint),onClick = { chooseDiagnostic(ConsoleTool.PipeCheck) })
                            ListRow(R.drawable.ic_terminal,s(R.string.local_console_pty),
                                s(R.string.local_console_pty_hint),onClick = { chooseDiagnostic(ConsoleTool.PtyCheck) })
                        }
                        Text(s(R.string.local_console_pick_hint),style = Small,color = Muted,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                    item {
                        Text(s(R.string.local_console_help),style = Body,color = Muted)
                        if (reviewed == null) Text(s(R.string.local_console_examples),style = Mono,color = Ink,
                            modifier = Modifier.padding(top = 10.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalConsoleStatus(result: ShellResult) {
    val text = when (result.state) {
        ShellState.Finished -> result.exitCode?.let { s(R.string.local_console_exit,it) }
            ?: s(R.string.local_console_no_exit)
        ShellState.Unavailable -> s(R.string.local_console_failed)
        ShellState.BindRefused -> s(R.string.local_console_bind_refused)
        ShellState.ServiceLost -> s(R.string.local_console_connection_lost)
        ShellState.BindDeadline -> s(R.string.local_console_bind_timeout)
        ShellState.ResponseDeadline -> s(R.string.local_console_reply_timeout)
        ShellState.ToolUnavailable -> s(R.string.local_console_tool_unavailable)
        ShellState.ToolFailed -> s(R.string.local_console_tool_failed)
        ShellState.ToolDeadline -> s(R.string.local_console_tool_timeout)
        ShellState.PtyNativeUnavailable -> s(R.string.local_console_pty_native_unavailable)
        ShellState.Stopped -> s(R.string.local_console_stopped)
    }
    Text(text,style = Body,color = if (result.exitCode == 0) Ink else Orange,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (result.state == ShellState.Finished && result.text.isEmpty())
        Text(s(R.string.local_console_empty),style = Body,color = Muted)
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun LocalConsoleInput(draft: TextFieldState, enabled: Boolean) {
    val label = s(R.string.local_console_input)
    val platform = LocalClipboard.current
    val isolated = remember(platform) { object : Clipboard by platform {
        override suspend fun getClipEntry(): ClipEntry? = null
        override suspend fun setClipEntry(clipEntry: ClipEntry?) = Unit
    } }
    CompositionLocalProvider(LocalClipboard provides isolated) {
        BasicSecureTextField(draft,Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(8.dp)
            .onPreviewKeyEvent { event ->
                val key = event.nativeKeyEvent
                val meta = KeyEvent.normalizeMetaState(key.metaState)
                when (key.keyCode) {
                    KeyEvent.KEYCODE_PASTE -> true
                    KeyEvent.KEYCODE_V -> meta and (KeyEvent.META_CTRL_ON or KeyEvent.META_META_ON) != 0
                    KeyEvent.KEYCODE_INSERT -> meta and KeyEvent.META_SHIFT_ON != 0
                    else -> false
                }
            }.semantics { contentDescription = label; pasteText { false } }.filterTextContextMenuComponents { false },
            enabled = enabled,inputTransformation = InputTransformation.maxLength(64),
            textObfuscationMode = TextObfuscationMode.Visible,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password,autoCorrectEnabled = false),
            textStyle = Mono.copy(color = Ink),cursorBrush = SolidColor(Accent),
            decorator = { input -> Box {
                if (draft.text.isEmpty()) Text(s(R.string.local_console_example),style = Mono,color = Dim)
                input()
            } })
    }
}
