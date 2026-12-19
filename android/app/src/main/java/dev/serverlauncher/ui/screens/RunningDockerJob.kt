package dev.serverlauncher.ui.screens

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.serverlauncher.data.*
import kotlinx.coroutines.*
import uniffi.server_launcher_core.DockerProgress

/** The task itself owns the bounded buffer. Stop observing when hidden; never resubmit. */
@Composable
internal fun RunningDockerJob(
    name: String, action: EngineChange, read: (ULong) -> DockerProgress?, leave: (DockerProgress?) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val started = remember(read) { System.currentTimeMillis() }
    var observed by remember(read) { mutableStateOf<DockerProgress?>(null) }
    LaunchedEffect(read, lifecycle) {
        var revision = 0uL
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                delay(800)
                val update = try {
                    withContext(Dispatchers.Default) { read(revision) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The reviewed task may have returned and released its handle.
                    break
                } ?: continue
                currentCoroutineContext().ensureActive()
                if (lifecycle.currentState != Lifecycle.State.RESUMED || update.revision <= revision) continue
                revision = update.revision
                observed = update
            }
        }
    }
    val snapshot = observed
    val job = remember(action, started, snapshot) { EngineJob(action, started, watchedDockerOutput(snapshot, true)) }
    // Do not fetch a newer native buffer on exit. Keep only the latest snapshot already admitted here.
    DockerJobDetails(name, job, live = true, liveOwner = read, back = { leave(snapshot) })
}
