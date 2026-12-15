package dev.serverlauncher.ui.screens

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.SecureWindow
import dev.serverlauncher.ui.nav.Actions
import uniffi.server_launcher_core.SavedServer

/** No WebView, browser delegation, local listener or persisted request history. */
@Composable
internal fun ProjectPreview(a: Actions, subtitle: String, server: SavedServer, close: () -> Unit) {
    SecureWindow()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { close() }
    val request = remember(a.verifiedSession, server) {
        remoteRequest(a, ActivityKind.Http, R.string.project_http_notice) { it.prepareProjectPreview(server) }
    }
    var result by remember(request) { mutableStateOf<ExecutionOutput?>(null) }
    val response = result
    if (response != null) ExecutionResult(subtitle, response, close)
    else WorkReview(a, subtitle, request) { output ->
        if (output == null) close() else result = output.projectPreview()
    }
}
