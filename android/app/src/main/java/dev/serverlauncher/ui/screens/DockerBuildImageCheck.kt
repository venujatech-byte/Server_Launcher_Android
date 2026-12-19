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
import dev.serverlauncher.data.checkedBuildImageDetails
import dev.serverlauncher.data.isCheckedImageId
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.KeyValueCard
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import uniffi.server_launcher_core.PanelRow
import uniffi.server_launcher_core.Session

private enum class CheckedImageRead { Tag, Details }

/** Same reviewed tag and current SSH connection. Never re-run or rewrite the job's status. */
@Composable
internal fun DockerImageTagCheck(
    tag: String, owner: Session, pull: Boolean, successfulBuild: Boolean = false, ownsJob: () -> Boolean,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val check = remember(tag, owner, pull, successfulBuild, lifecycle) { DockerBuildRecheck() }
    val current by rememberUpdatedState(ownsJob)
    var readJob by remember(check) { mutableStateOf<Job?>(null) }
    var reading by remember(check) { mutableStateOf<CheckedImageRead?>(null) }
    var image by remember(check) { mutableStateOf<String?>(null) }
    var unavailable by remember(check) { mutableStateOf(false) }
    var details by remember(check) { mutableStateOf<List<PanelRow>?>(null) }
    var detailsUnavailable by remember(check) { mutableStateOf(false) }

    fun resetDetails() {
        details = null
        detailsUnavailable = false
    }
    fun retire() {
        check.retire()
        readJob?.cancel()
        readJob = null
        reading = null
        image = null
        unavailable = false
        resetDetails()
    }
    val focused = reviewWindowFocus(check, ::retire)
    fun ownsView() = current() && lifecycle.currentState == Lifecycle.State.RESUMED && focused()
    fun <T> read(
        kind: CheckedImageRead, reset: () -> Unit, fetch: suspend () -> T?, observed: (T?) -> Unit,
    ) {
        val ticket = check.begin(ownsView()) ?: return
        reset()
        reading = kind
        readJob = scope.launch {
            val result = try {
                if (ownsView()) fetch() else null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            when (check.complete(ticket, ownsView())) {
                DockerBuildRecheck.Completion.Stale -> Unit
                DockerBuildRecheck.Completion.Retired -> reading = null
                DockerBuildRecheck.Completion.Visible -> {
                    reading = null
                    observed(result)
                }
            }
        }
    }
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
            val note = when {
                successfulBuild -> R.string.engine_successful_build_image_note
                pull -> R.string.engine_pull_recheck_note
                else -> R.string.engine_build_recheck_note
            }
            Text(s(note), color = Muted, style = Body)
            TextButton(onClick = {
                read(CheckedImageRead.Tag, reset = {
                    image = null
                    unavailable = false
                    resetDetails()
                }, fetch = { owner.checkDockerBuildImage(tag).takeIf(::isCheckedImageId) }) {
                    image = it
                    unavailable = it == null
                }
            }, enabled = reading == null) {
                Text(s(when {
                    reading == CheckedImageRead.Tag -> R.string.engine_build_recheck_wait
                    successfulBuild -> R.string.engine_check_current_build_tag
                    else -> R.string.engine_build_recheck
                }))
            }
            image?.let { id ->
                Text(s(R.string.engine_build_recheck_id), color = Muted, style = Small)
                SelectionContainer { Text(id, color = Ink, style = Mono) }
                if (successfulBuild) {
                    val checked = details
                    if (checked == null) {
                        TextButton(onClick = {
                            if (image != id) return@TextButton
                            read(CheckedImageRead.Details, reset = ::resetDetails, fetch = {
                                checkedBuildImageDetails(id, owner.inspectCheckedBuildImage(id))
                            }) {
                                details = it
                                detailsUnavailable = it == null
                            }
                        }, enabled = reading == null) {
                            Text(s(if (reading == CheckedImageRead.Details) R.string.engine_check_current_image_wait
                                else R.string.engine_view_current_build_image))
                        }
                        if (detailsUnavailable)
                            Text(s(R.string.engine_current_build_image_unavailable), color = Orange, style = Body)
                    } else {
                        Text(s(R.string.engine_current_build_image_details), color = Ink, style = Label)
                        KeyValueCard(*checked.map { it.title to it.subtitle }.toTypedArray())
                    }
                }
            }
            if (unavailable) Text(s(R.string.engine_build_recheck_unavailable), color = Orange, style = Body)
        }
    }
}
