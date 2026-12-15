package dev.serverlauncher.ui.screens

import android.net.Uri
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*

/** Preactivate one document, never an image. Opening the picker during a session would end it. */
internal class FramePicker(
    val document: AndroidDocument?, val loading: Boolean, val error: Int,
    val choose: () -> Unit, val take: () -> AndroidDocument?,
)

@Composable
internal fun rememberFramePicker(a: Actions): FramePicker? {
    val route = FileScope.current(a)
    if (a.preview || a.deviceWorkspace || !route.permits(FileChoice.FramePng)) return null
    val context = LocalContext.current.applicationContext
    val access = LocalAccess.current
    var selected by remember(route) { mutableStateOf<Uri?>(null) }
    var prepared by remember(route) { mutableStateOf<AndroidDocument?>(null) }
    var error by remember(route) { mutableIntStateOf(0) }
    fun take(): AndroidDocument? {
        val ready = prepared
        prepared = null
        selected = null
        return ready
    }

    val pick = rememberScopedPicker(a,route,false,{ error = it }) { choice,uris ->
        if (choice == FileChoice.FramePng) selected = uris.single()
        else error = R.string.file_pick_expired
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        if (access?.challenge?.current != true) take()
    }
    LaunchedEffect(route,selected) {
        val uri = selected ?: return@LaunchedEffect
        try {
            val target = context.frameDestination(uri)
            if (selected != uri) return@LaunchedEffect
            prepared = target
            delay(300_000L)
            if (prepared === target) { take(); error = R.string.file_pick_expired }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { take(); error = R.string.png_bad_file }
    }
    if (prepared != null) SecureWindow()
    return FramePicker(prepared,selected != null && prepared == null,error,{
        take()
        error = 0
        pick(FileChoice.FramePng)
    },::take)
}

@Composable
internal fun FramePreparation(picker: FramePicker) {
    var review by remember { mutableStateOf(false) }
    val file = picker.document
    when {
        file != null -> {
            SectionHeader(s(R.string.png_ready),s(R.string.png_forget)) { picker.take() }
            Text(file.displayName,style = Mono,color = Ink)
            Text(s(R.string.png_next),style = Body,color = Muted)
        }
        picker.loading -> Text(s(R.string.png_checking),style = Body,color = Muted)
        review -> {
            Text(s(R.string.png_setup_warning),style = Body,color = Muted)
            BottomActions(s(R.string.png_choose),{ review = false; picker.choose() },
                s(R.string.cancel_run),{ review = false })
        }
        else -> TextButton({ review = true }) { Text(s(R.string.png_prepare)) }
    }
    if (picker.error != 0) Text(s(picker.error),style = Body,color = Red)
}

@Composable
internal fun FrameReconnect(a: Actions) {
    val route = a.connection ?: return
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(a)
    val protected = route.host.config?.unlock == true
    val connect: () -> Unit = {
        scope.launch {
            if (latest.connection === route && !latest.covered && !route.busy) route.load(unlocked = protected)
        }
    }
    TextButton({ if (protected) a.unlock(connect) else connect() },enabled = !route.busy) {
        Text(s(if (route.busy) R.string.connecting else R.string.png_connect))
    }
    if (route.error != 0) Text(s(route.error),style = Body,color = Red)
}
