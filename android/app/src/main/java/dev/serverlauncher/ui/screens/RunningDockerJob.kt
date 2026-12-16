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
internal fun RunningDockerJob(name: String, action: EngineChange, read: (ULong) -> DockerProgress?, leave: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var job by remember(read) { mutableStateOf(EngineJob(action, System.currentTimeMillis(), ExecutionOutput())) }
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
                revision = update.revision
                job = job.copy(result = ExecutionOutput(update.stdout, update.stderr, truncated = update.truncated))
            }
        }
    }
    DockerJobDetails(name, job, live = true, liveOwner = read, back = leave)
}
