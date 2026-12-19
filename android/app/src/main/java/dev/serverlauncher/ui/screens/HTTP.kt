package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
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
    SecureWindow()
    val scope = rememberCoroutineScope()
    var raw by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf(emptyList<HttpTemplate>()) }
    // Keep the list's search/method when an editor temporarily replaces it, but never across workspaces.
    var listFilter by remember { mutableStateOf(HttpRouteFilter()) }
    // Only timing and status for the exact saved route, never the response or request body.
    var statuses by remember { mutableStateOf(emptyMap<HttpTemplate, HttpStatus>()) }
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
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
            statuses = statuses.filterKeys { it in templates }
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
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (a.preferences.requiresLock) closeEditor() }
    LaunchedEffect(a.covered) { if (a.covered) { pending = null; confirmation = null } }
    BackHandler(enabled = draft != null, onBack = ::closeEditor)

    fun change(next: HttpDraft) {
        if (worker != null) return
        draft = next
        result = null
        error = null
        notice = null
    }
    fun update(template: HttpTemplate) {
        if (!loaded || saving || a.covered || confirmation !== template) return
        confirmation = null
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
                statuses = statuses.filterKeys { it in next }
                if (deleting) closeEditor() else notice = "Saved to this workspace."
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                error = "Could not save. Refresh before retrying. Up to 100 templates are allowed."
            } finally { saving = false }
        }
    }
    fun send(plan: HttpPlan) {
        if (a.preview || a.covered || worker != null || pending !== plan) return
        val route = saved.singleOrNull {
            it.name == draft?.name && it.method == draft?.method && it.address == draft?.address
        }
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
                if (route != null && route in saved) {
                    // Reinsert the exact saved route last; retain status and latency only.
                    statuses = (statuses - route) + (route to HttpStatus(reply.status, reply.elapsedMs))
                }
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
    val list = remember(saved,statuses,listFilter) { visibleHttpRoutes(saved,statuses,listFilter) }
    val lastRoute = list.latest?.route
    ScreenScaffold(s(if (editor == null) R.string.http_requests_title else R.string.http_edit_request),
        s(R.string.http_phone_subtitle, name), back,
        scroll = editor != null,
        trailing = {
            if (!saving && !running) TextButton({ reload++; error = null }) { Text("Refresh") }
        },
        actions = {
            if (editor == null) {
                if (lastRoute != null) BottomActions(s(R.string.http_open_last), {
                    // Do not open the old selection if a filter/save changed before this tap was dispatched.
                    if (visibleHttpRoutes(saved,statuses,listFilter).latest?.route == lastRoute)
                        change(lastRoute.draft())
                }, icon = R.drawable.ic_globe)
            } else if (running) BottomActions("Cancel request", {
                worker?.cancel()
                notice = "Stopped waiting. The server may have received your request."
            })
            else BottomActions(s(R.string.http_review_request), {
                if (!a.preview) try {
                    pending = editor.prepare()
                    error = null
                } catch (e: IllegalArgumentException) { error = e.message }
            }, s(R.string.http_save_route), {
                if (!loaded) error = "Refresh saved requests first."
                else try {
                    removing = false
                    confirmation = editor.template()
                    error = null
                } catch (e: IllegalArgumentException) { error = e.message }
            }, icon = R.drawable.ic_play, secondaryIcon = R.drawable.ic_check)
        }) {
        error?.let { Text(it, color = Red, style = Body, modifier = Modifier.padding(bottom = 12.dp)) }
        notice?.let { Text(it, color = Blue, style = Body, modifier = Modifier.padding(bottom = 12.dp)) }
        if (editor == null) {
            HttpRoutes(a, saved, statuses, loaded, newRequest = { change(HttpDraft()) },
                currentFilter = listFilter, updateFilter = { listFilter = it }, selection = list, change = ::change)
        } else {
            if (!running) {
                HttpEditor(editor, ::change)
                Spacer(Modifier.height(16.dp))
            }
            SegmentedTabs(listOf("Headers", "Body", "Response"), tab) { if (!running) tab = it }
            Spacer(Modifier.height(14.dp))
            when (tab) {
                0 -> HttpInput(s(R.string.http_headers_title), editor.headers, s(R.string.http_headers_hint), 8192) {
                    change(editor.copy(headers = it))
                }
                1 -> HttpInput(s(R.string.http_body_title), editor.body, s(R.string.http_body_hint), 65536) {
                    change(editor.copy(body = it))
                }
                else -> HttpResponse(result, running)
            }
            if (!running) {
                Spacer(Modifier.height(14.dp))
                HttpDirectNotice()
                Spacer(Modifier.height(8.dp))
                Text(s(R.string.http_route_save_note), style = Body, color = Muted)
                saved.firstOrNull { it.name.equals(editor.name.trim(), true) }?.let { template ->
                    TextButton({ removing = true; confirmation = template }) { Text("Remove saved route", color = Red) }
                }
            }
        }
    }
    pending?.let { plan ->
        ConfirmOnce("Send from this phone?", plan.review, "Send once", { pending = null }, !a.covered) { send(plan) }
    }
    confirmation?.let { template ->
        val exists = saved.any { it.name.equals(template.name, true) }
        val title = when { removing -> "Remove this saved route?"; exists -> "Replace saved route?"; else -> "Save this route?" }
        ConfirmOnce(title, template.name + "\n" + template.method + " " + template.address +
            if (removing) "" else "\n\nCheck the route and name contain no secrets. Nothing will be sent.",
            if (removing) "Remove" else "Save", { confirmation = null }, !a.covered) {
            update(template)
        }
    }
}
