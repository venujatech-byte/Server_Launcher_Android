package dev.serverlauncher.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.readNotebook
import uniffi.server_launcher_core.saveNotebook

@Composable
fun HTTP(a: Actions, name: String): Unit = key(a.workspace) {
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        val alreadySecure = window?.attributes?.flags?.and(FLAG_SECURE) != 0
        if (!alreadySecure) window?.addFlags(FLAG_SECURE)
        onDispose { if (!alreadySecure) window?.clearFlags(FLAG_SECURE) }
    }
    val scope = rememberCoroutineScope()
    var raw by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf(emptyList<HttpTemplate>()) }
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf<HttpDraft?>(null) }
    var pending by remember { mutableStateOf<HttpPlan?>(null) }
    var confirmation by remember { mutableStateOf<HttpTemplate?>(null) }
    var removing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<HttpReply?>(null) }
    var worker by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var tab by remember { mutableIntStateOf(0) }
    val running = worker != null

    LaunchedEffect(reload) {
        if (!a.preview) try {
            loaded = false
            val (snapshot, templates) = withContext(Dispatchers.IO) {
                val data = readNotebook(a.workspace, "http")
                data to readHttpTemplates(data)
            }
            raw = snapshot
            saved = templates
            loaded = true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            error = "Could not read saved requests. Unlock the workspace and refresh."
        }
    }
    fun closeEditor() {
        worker?.cancel()
        pending = null
        confirmation = null
        draft = null
        result = null
        error = null
        notice = null
        tab = 0
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { closeEditor() }
    BackHandler(enabled = draft != null, onBack = ::closeEditor)

    fun change(next: HttpDraft) {
        if (worker != null) return
        draft = next
        result = null
        error = null
        notice = null
    }
    fun update(template: HttpTemplate) {
        if (!loaded || saving) return
        saving = true
        val remaining = saved.filterNot { it.name.equals(template.name, ignoreCase = true) }
        val next = if (removing) remaining else listOf(template) + remaining
        val previous = raw
        val deleting = removing
        scope.launch {
            try {
                val encoded = withContext(Dispatchers.IO) {
                    writeHttpTemplates(next).also { saveNotebook(a.workspace, "http", previous, it) }
                }
                raw = encoded
                saved = next
                if (deleting) closeEditor() else notice = "Saved to this workspace."
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                error = "Could not save. Refresh before retrying. Up to 100 templates are allowed."
            } finally { saving = false }
        }
    }
    fun send(plan: HttpPlan) {
        if (a.preview || worker != null || pending !== plan) return
        pending = null
        result = null
        error = null
        notice = null
        tab = 2
        ActivityLog.record(a.workspace, ActivityKind.Http, ActivityResultCode.Started)
        worker = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val reply = plan.send()
                result = reply
                ActivityLog.record(a.workspace, ActivityKind.Http,
                    if (reply.status in 200..299) ActivityResultCode.Success else ActivityResultCode.Warning)
            } catch (e: CancellationException) {
                ActivityLog.record(a.workspace, ActivityKind.Http, ActivityResultCode.Cancelled)
                throw e
            } catch (e: Exception) {
                error = httpFailure(e)
                ActivityLog.record(a.workspace, ActivityKind.Http, ActivityResultCode.Failed)
            } finally { worker = null }
        }
        worker?.start()
    }

    val editor = draft
    val back: () -> Unit = if (editor == null) a.back else ::closeEditor
    ScreenScaffold(if (editor == null) "HTTP requests" else "Edit request", "$name / From this phone", back,
        trailing = {
            if (!saving && !running) TextButton({ reload++; error = null }) { Text("Refresh") }
        },
        actions = {
            if (editor == null) BottomActions("New request", { change(HttpDraft()) }, icon = R.drawable.ic_plus)
            else if (running) BottomActions("Cancel request", {
                worker?.cancel()
                notice = "Stopped waiting. The server may have received your request."
            })
            else BottomActions("Review request", {
                if (!a.preview) try {
                    pending = editor.prepare()
                    error = null
                } catch (e: IllegalArgumentException) { error = e.message }
            }, "Save route", {
                if (!loaded) error = "Refresh saved requests first."
                else try {
                    removing = false
                    confirmation = editor.template()
                    error = null
                } catch (e: IllegalArgumentException) { error = e.message }
            }, icon = R.drawable.ic_play)
        }) {
        error?.let { Text(it, color = Red, style = Body, modifier = Modifier.padding(bottom = 12.dp)) }
        notice?.let { Text(it, color = Blue, style = Body, modifier = Modifier.padding(bottom = 12.dp)) }
        if (editor == null) {
            SearchField(filter, "Search saved requests", { filter = it.take(128) })
            Spacer(Modifier.height(18.dp))
            SectionHeader("Saved routes")
            val shown = saved.filter { it.name.contains(filter, true) || it.address.contains(filter, true) }
            if (shown.isEmpty()) Text(if (loaded && saved.isEmpty()) "Save a route to use it again."
                else if (loaded) "No matching requests." else "No requests loaded.", style = Body, color = Muted)
            else Rows {
                shown.forEach { entry ->
                    ListRow(R.drawable.ic_globe, entry.name, entry.method + "  " + entry.address, Tone.Info, {
                        change(HttpDraft(entry.name, entry.method, entry.address))
                    })
                }
            }
            Spacer(Modifier.height(20.dp))
            InfoBanner(Tone.Info, "Direct connection", "Requests leave this phone, not an SSH host. Localhost means this phone. Redirects are not followed.")
        } else {
            if (!running) {
                HttpEditor(editor, ::change)
                Spacer(Modifier.height(16.dp))
            }
            SegmentedTabs(listOf("Headers", "Body", "Response"), tab) { if (!running) tab = it }
            Spacer(Modifier.height(14.dp))
            when (tab) {
                0 -> HttpInput(editor.headers, "One header per line: Name: value", 8192) { change(editor.copy(headers = it)) }
                1 -> HttpInput(editor.body, "UTF-8 request body", 65536) { change(editor.copy(body = it)) }
                else -> HttpResponse(result, running)
            }
            if (!running) {
                Spacer(Modifier.height(14.dp))
                Text("Only the name, method and non-secret route can be saved. Headers, input and responses are temporary.",
                    style = Body, color = Muted)
                saved.firstOrNull { it.name.equals(editor.name.trim(), true) }?.let { template ->
                    TextButton({ removing = true; confirmation = template }) { Text("Remove saved route", color = Red) }
                }
            }
        }
    }
    pending?.let { plan ->
        HttpConfirm("Send from this phone?", plan.review, "Send once", { pending = null }) { send(plan) }
    }
    confirmation?.let { template ->
        val exists = saved.any { it.name.equals(template.name, true) }
        val title = when { removing -> "Remove this saved route?"; exists -> "Replace saved route?"; else -> "Save this route?" }
        HttpConfirm(title, template.name + "\n" + template.method + " " + template.address +
            if (removing) "" else "\n\nCheck the route and name contain no secrets. Nothing will be sent.",
            if (removing) "Remove" else "Save", { confirmation = null }) {
            confirmation = null
            update(template)
        }
    }
}

@Composable
private fun HttpEditor(draft: HttpDraft, change: (HttpDraft) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Rows {
        FieldRow("Name", draft.name, onValue = { if (it.length <= 64) change(draft.copy(name = it)) })
        Box {
            FieldRow("Method", draft.method, onClick = { menu = true }) { Glyph(R.drawable.ic_chevron_down, Blue) }
            DropdownMenu(menu, { menu = false }) {
                httpMethods.forEach { method ->
                    DropdownMenuItem({ Text(method) }, { change(draft.copy(method = method)); menu = false })
                }
            }
        }
        FieldRow("Endpoint · HTTPS or local HTTP", draft.address, true, onValue = {
            if (it.length <= 4096) change(draft.copy(address = it))
        })
    }
}

@Composable
private fun HttpInput(value: String, hint: String, limit: Int, change: (String) -> Unit) {
    Card(color = Inset) {
        BasicTextField(value, { if (it.length <= limit) change(it) },
            Modifier.fillMaxWidth().heightIn(min = 150.dp, max = 300.dp).padding(16.dp),
            textStyle = Mono.copy(color = Ink), cursorBrush = SolidColor(Accent),
            decorationBox = { input -> Box { if (value.isEmpty()) Text(hint, style = Body, color = Dim); input() } })
    }
}

@Composable
private fun HttpResponse(reply: HttpReply?, running: Boolean) {
    val context = LocalContext.current
    if (reply == null) Text(if (running) "Waiting for a response…" else "No response yet.", color = Muted, style = Body)
    else {
        StatusChip("HTTP " + reply.status + "  ·  " + reply.elapsedMs + " ms",
            if (reply.status in 200..299) Tone.Good else Tone.Warn)
        Spacer(Modifier.height(12.dp))
        if (reply.truncated) Text("Bounded preview. Part of the response was omitted.", color = Orange, style = Body)
        val text = reply.headers + "\n" + if (reply.binary) "Binary body not displayed." else reply.body
        MonoBlock("Response preview", listOf(text)) {
            val data = ClipData.newPlainText("HTTP preview", text)
            data.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(data)
        }
    }
}

@Composable
private fun HttpConfirm(title: String, text: String, action: String, close: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(title) },
        text = { Text(text, modifier = Modifier.verticalScroll(rememberScrollState()), style = Mono) },
        dismissButton = { TextButton(close) { Text("Cancel") } },
        confirmButton = { TextButton(confirm) { Text(action) } })
}
