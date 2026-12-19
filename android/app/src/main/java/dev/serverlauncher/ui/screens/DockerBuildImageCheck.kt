package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.DockerBuildRecheck
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.Session

/** Same reviewed tag and current SSH connection. Never re-run or rewrite the job's status. */
@Composable
internal fun DockerImageTagCheck(tag: String, owner: Session, pull: Boolean, ownsJob: () -> Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val check = remember(tag, owner, pull, lifecycle) { DockerBuildRecheck() }
    val current by rememberUpdatedState(ownsJob)
    var readJob by remember(check) { mutableStateOf<Job?>(null) }
    var checking by remember(check) { mutableStateOf(false) }
    var image by remember(check) { mutableStateOf<String?>(null) }
    var unavailable by remember(check) { mutableStateOf(false) }
    fun retire() {
        check.retire()
        readJob?.cancel()
        readJob = null
        checking = false
        image = null
        unavailable = false
    }
    val focused = reviewWindowFocus(check, ::retire)
    fun ownsView() = current() && lifecycle.currentState == Lifecycle.State.RESUMED && focused()
    val owned = current()
    LaunchedEffect(owned, check) { if (!owned) retire() }
    DisposableEffect(lifecycle, check) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_DESTROY) retire()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            check.retire()
            readJob?.cancel()
        }
    }
    if (!owned) return
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(s(R.string.engine_build_recheck_tag, tag), color = Ink, style = Label)
            Text(s(if (pull) R.string.engine_pull_recheck_note else R.string.engine_build_recheck_note),
                color = Muted, style = Body)
            TextButton(onClick = {
                val ticket = check.begin(ownsView()) ?: return@TextButton
                checking = true
                image = null
                unavailable = false
                readJob = scope.launch {
                    val observed = try {
                        // Check ownership again before initiating the native read.
                        if (ownsView()) owner.checkDockerBuildImage(tag) else null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    when (check.complete(ticket, ownsView())) {
                        DockerBuildRecheck.Completion.Stale -> Unit
                        DockerBuildRecheck.Completion.Retired -> checking = false
                        DockerBuildRecheck.Completion.Visible -> {
                            checking = false
                            image = observed
                            unavailable = observed == null
                        }
                    }
                }
            }, enabled = !checking) {
                Text(s(if (checking) R.string.engine_build_recheck_wait else R.string.engine_build_recheck))
            }
            image?.let { id ->
                Text(s(R.string.engine_build_recheck_id), color = Muted, style = Small)
                SelectionContainer { Text(id, color = Ink, style = Mono) }
            }
            if (unavailable) Text(s(R.string.engine_build_recheck_unavailable), color = Orange, style = Body)
        }
    }
}
