package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun BasicShellRow() {
    val app = LocalContext.current.applicationContext
    val supported = remember(app) { app.supportsBasicShell() }
    var open by remember { mutableStateOf(false) }
    ListRow(R.drawable.ic_terminal, "Android shell",
        if (supported) "Built in · isolated · no root" else "Requires Android 9+ and process isolation",
        onClick = if (supported) ({ open = true }) else null)
    if (open) BasicShellDialog { open = false }
}

@Composable
private fun BasicShellDialog(close: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var task by remember { mutableStateOf<Job?>(null) }
    val running = task != null
    var line by remember { mutableStateOf("") }
    var review by remember { mutableStateOf<String?>(null) }
    var output by remember { mutableStateOf<String?>(null) }
    val dismiss = { task?.cancel(); line = ""; review = null; output = null; close() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { dismiss() }
    AlertDialog(onDismissRequest = dismiss, containerColor = SurfaceColor,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Android shell") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Isolated shell · 16 KiB output. A stop is requested after 6 s, but the shell or its children may keep running. Do not enter secrets.", style = Body)
                BasicTextField(line, { if (it.length <= 1024) line = it }, enabled = !running,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = "Android command" },
                    textStyle = Mono.copy(color = Ink), cursorBrush = SolidColor(Accent),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false), singleLine = true,
                    decorationBox = { input -> Box { if (line.isEmpty()) Text("Try: id", style = Mono, color = Dim); input() } })
                if (line.isNotEmpty() && !validShellLine(line)) Text("Use one line of visible text.", style = Body)
                output?.let { Box(Modifier.weight(1f, fill = false)) { ReviewText(it) } }
            }
        },
        dismissButton = { TextButton(dismiss) { Text(if (!running) "Close" else "Stop waiting") } },
        confirmButton = {
            TextButton({ review = line }, enabled = !running && validShellLine(line)) {
                Text(if (!running) "Review" else "Running…")
            }
        })
    review?.let { approved ->
        ConfirmOnce("Run on this phone?", approved, "Run once", { review = null }, !running && line == approved) {
            review = null
            line = ""
            output = null
            task = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                output = app.runBasicShell(approved) ?: "Isolated shell unavailable or timed out. No fallback was used."
                task = null
            }
            task?.start()
        }
    }
}
