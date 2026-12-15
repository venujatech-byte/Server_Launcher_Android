package dev.serverlauncher.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.os.SystemClock
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*

@Composable
internal fun HttpEditor(draft: HttpDraft, change: (HttpDraft) -> Unit) {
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
internal fun HttpInput(value: String, hint: String, limit: Int, change: (String) -> Unit) {
    Card(color = Inset) {
        BasicTextField(value, { if (it.length <= limit) change(it) },
            Modifier.fillMaxWidth().heightIn(min = 150.dp, max = 300.dp).padding(16.dp),
            textStyle = Mono.copy(color = Ink), cursorBrush = SolidColor(Accent),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            decorationBox = { input -> Box { if (value.isEmpty()) Text(hint, style = Body, color = Dim); input() } })
    }
}

@Composable
internal fun HttpResponse(reply: HttpReply?, running: Boolean) {
    if (reply == null) Text(if (running) "Waiting for a response…" else "No response yet.", color = Muted, style = Body)
    else {
        StatusChip("HTTP " + reply.status + "  ·  " + reply.elapsedMs + " ms",
            if (reply.status in 200..299) Tone.Good else Tone.Warn)
        Spacer(Modifier.height(12.dp))
        if (reply.truncated) Text("Bounded preview. Part of the response was omitted.", color = Orange, style = Body)
        HttpPart("Response headers", reply.headers)
        when {
            reply.binary -> Text("Binary or encoded body not displayed.", color = Muted, style = Body)
            reply.body.isEmpty() -> Text("No response body.", color = Muted, style = Body)
            else -> HttpPart("Response body", reply.body)
        }
    }
}

@Composable
private fun HttpPart(title: String, text: String) {
    val context = LocalContext.current
    var message by remember(text) { mutableStateOf<String?>(null) }
    SectionHeader(title, "Copy preview") {
        message = try {
            val data = ClipData.newPlainText(title, readableOutput(text))
            data.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            requireNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(data)
            "Copied the visible preview."
        } catch (_: RuntimeException) { "Clipboard unavailable." }
    }
    message?.let { Text(it, style = Small, color = Muted) }
    HttpText(text)
}

@Composable
private fun HttpText(text: String) {
    // A 64 KiB newline-heavy payload must not be measured as one enormous Text node.
    val chunks = remember(text) { outputChunks(text) }
    val scroll = remember(text) { LazyListState() }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp), state = scroll) { outputBlocks(chunks) }
}

@Composable
internal fun HttpConfirm(title: String, text: String, action: String, close: () -> Unit, confirm: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val gate = remember(title, text) { ReviewGate(SystemClock.elapsedRealtime()) }
    val dismiss = { gate.retire(); close() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { dismiss() }
    DisposableEffect(gate) { onDispose { gate.retire() } }
    LaunchedEffect(gate) { delay(ReviewGate.WINDOW); dismiss() }
    AlertDialog(onDismissRequest = dismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(title) },
        text = { HttpText(text) },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } },
        confirmButton = {
            TextButton({
                if (gate.admit(SystemClock.elapsedRealtime(), lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)))
                    confirm()
                else dismiss()
            }) { Text(action) }
        })
}
