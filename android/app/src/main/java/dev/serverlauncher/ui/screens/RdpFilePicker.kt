package dev.serverlauncher.ui.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*

internal object PickRdpFile : ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false).putExtra(Intent.EXTRA_LOCAL_ONLY, true)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data?.takeIf {
        resultCode == Activity.RESULT_OK && intent.clipData == null && validGrantUri(it) &&
            !DocumentsContract.isTreeUri(it)
    }
}

internal class RdpFileGate : PickerHandoff<FileScope, Unit, Unit>() {
    fun begin(route: FileScope) = issue(route, Unit, Unit, 1)
}

internal class RdpFileChoice(val busy: Boolean, val document: RdpDocument?)

/** Only on the SSH-verified RDP loopback route, before opening the viewer's login dialog. */
@Composable
internal fun RdpFilePicker(a: Actions): RdpFileChoice? {
    if (a.preview || a.covered || a.deviceWorkspace || a.connection == null) return null
    val route = FileScope.current(a)
    return key(a.connection, route) { RdpFilePicker(a, route) }
}

@Composable
private fun RdpFilePicker(a: Actions, route: FileScope): RdpFileChoice {
    val host = LocalActivity.current as ComponentActivity
    val app = host.applicationContext
    val gate = remember(host) { ViewModelProvider(host)[RdpFileGate::class.java] }
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(a)
    val session = a.verifiedSession
    var resumed by remember { mutableStateOf(false) }
    var token by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var ready by remember { mutableStateOf<RdpDocument?>(null) }
    var failed by remember { mutableStateOf(false) }
    fun forget() { job?.cancel(); job = null; ready?.close(); ready = null }
    fun cancel() { token?.let(gate::clear); token = null; forget(); failed = false }
    fun invalidate() { if (job != null || ready != null) { forget(); failed = true } }
    DisposableEffect(session) { onDispose { invalidate() } }
    DisposableEffect(gate) { onDispose { cancel() } }
    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false; invalidate() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (a.preferences.requiresLock) cancel() }

    val id = token
    if (id != null) key(id) {
        val picker = rememberLauncherForActivityResult(PickRdpFile) { gate.receive(id, Unit, listOfNotNull(it)) }
        val ticket = gate.current?.takeIf { it.id == id }
        LaunchedEffect(id) {
            try {
                check(resumed && session != null && latest.verifiedSession === session)
                picker.launch(Unit)
            } catch (_: RuntimeException) { cancel(); failed = true }
        }
        LaunchedEffect(ticket?.id, ticket?.result, resumed, session) {
            if (!resumed) return@LaunchedEffect
            if (ticket == null || ticket.result?.isEmpty() == true) {
                cancel()
                failed = ticket == null
                return@LaunchedEffect
            }
            if (session == null || ticket.result == null || latest.verifiedSession !== session)
                return@LaunchedEffect
            val uri = gate.consume(id, route)?.result?.singleOrNull()
            token = null
            if (uri == null) { failed = true; return@LaunchedEffect }
            job = scope.launch(start = CoroutineStart.LAZY) {
                val file = app.readRdpDocument(uri, session)
                if (isActive && resumed && !latest.covered && latest.verifiedSession === session) {
                    ready = file
                    failed = file == null
                } else file?.close()
                if (job === coroutineContext.job) job = null
            }
            job?.start()
        }
        if (ticket?.result?.size == 1 && session == null) FrameReconnect(a)
    }

    val file = ready?.takeIf { it.available(session, SystemClock.elapsedRealtime()) }
    LaunchedEffect(ready) {
        val pending = ready ?: return@LaunchedEffect
        delay(pending.remaining(SystemClock.elapsedRealtime()))
        if (ready === pending) invalidate()
    }
    val invalid = failed || ready != null && file == null
    val busy = token != null || job != null || invalid
    if (!busy && file == null && session != null && a.preferences.requiresLock)
        Text("If Server Launcher locks while you choose a file, your selection is discarded.", style = Body, color = Orange)
    when {
        invalid -> {
            Text("Selection expired, was used, or could not be read. Remove it before continuing.", style = Body, color = Red)
            TextButton(::cancel) { Text("Remove selection") }
        }
        busy -> TextButton(::cancel) { Text("Cancel document selection") }
        file != null -> TextButton(::forget) { Text("Remove Shared.bin · ${file.size} bytes") }
        session != null -> TextButton({
            if (resumed && token == null && job == null && latest.verifiedSession === session) {
                forget()
                failed = false
                token = gate.begin(route)
            }
        }) { Text("Choose one read-only file · up to 1 MiB") }
    }
    return RdpFileChoice(busy, file)
}
