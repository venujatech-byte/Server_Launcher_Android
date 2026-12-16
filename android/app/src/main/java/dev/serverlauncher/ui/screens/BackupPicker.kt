package dev.serverlauncher.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Reattach an outstanding system picker after unlocking, never replay its launch or its result. */
@Composable
internal fun rememberBackupPicker(
    allowed: (Boolean) -> Boolean,
    failed: () -> Unit,
    selected: (Uri, Boolean) -> Unit
): Pair<Boolean, (Boolean) -> Unit> {
    // Save the pending request only. AndroidX pairs each registration with a random registry key.
    var generation by rememberSaveable { mutableLongStateOf(0L) }
    var pending by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var launch by remember { mutableStateOf(false) }
    val id = generation
    val save = pending
    if (save != null) key(id) {
        fun returned(uri: Uri?) {
            if (id != generation || save != pending) return
            pending = null
            if (uri != null && allowed(save)) {
                if (validGrantUri(uri)) selected(uri, save) else failed()
            }
        }
        val start: () -> Unit = if (save) {
            val picker = rememberLauncherForActivityResult(CreateDocument("application/octet-stream"), ::returned)
            fun() {
                val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
                picker.launch("server-launcher-$date.slbackup")
            }
        } else {
            val picker = rememberLauncherForActivityResult(OpenDocument(), ::returned)
            fun() { picker.launch(arrayOf("*/*")) }
        }
        val admitted = allowed(save)
        LaunchedEffect(id, admitted) {
            if (id != generation || save != pending) return@LaunchedEffect
            if (!admitted || !allowed(save)) {
                pending = null
                launch = false
            } else if (launch) {
                launch = false
                try { start() } catch (_: RuntimeException) {
                    pending = null
                    failed()
                }
            }
        }
    }
    val pick: (Boolean) -> Unit = { create ->
        if (allowed(create)) {
            generation++
            pending = create
            launch = true
        }
    }
    return (save != null) to pick
}
