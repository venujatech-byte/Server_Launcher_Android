package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.Glyph
import dev.serverlauncher.ui.kit.copySensitive
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*

private val ordinaryService = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,246}\\.service")

internal fun mainUnitPreviewAllowed(user: Boolean, unit: String, path: String?) =
    !user && ordinaryService.matches(unit) &&
        (path == "/usr/lib/systemd/system/$unit" || path == "/lib/systemd/system/$unit")

/** Explicit read only. The contents are scoped to this foreground Files visit and never saved. */
@Composable
internal fun UnitMainFilePreview(
    a: Actions, user: Boolean, unit: String, path: String?, visit: Any, revision: Int,
    currentScope: () -> Boolean,
) {
    if (a.covered || a.preview || a.deviceWorkspace) return
    Spacer(Modifier.height(12.dp))
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val owner = a.verifiedSession
            if (owner == null || path == null || !mainUnitPreviewAllowed(user,unit,path)) {
                Text(s(R.string.service_main_preview),style = Section,color = Ink)
                Text(s(R.string.service_preview_unsupported),style = Body,color = Muted)
            } else {
                val context = LocalContext.current
                val view = LocalView.current
                val lifecycle = LocalLifecycleOwner.current.lifecycle
                val latest by rememberUpdatedState(a)
                val stillCurrent by rememberUpdatedState(currentScope)
                key(a.workspace,owner,unit,path,visit,revision,view,lifecycle) {
                    val scope = rememberCoroutineScope()
                    var work by remember { mutableStateOf<Job?>(null) }
                    var content by remember { mutableStateOf<DisplayedUnitPreview?>(null) }
                    var copyReview by remember { mutableStateOf<UnitPreviewCopyReview?>(null) }
                    var failed by remember { mutableStateOf(false) }
                    fun allowed() = !latest.covered && !latest.preview && !latest.deviceWorkspace &&
                        latest.workspace == a.workspace && latest.verifiedSession === owner &&
                        view.isAttachedToWindow && view.hasWindowFocus() &&
                        lifecycle.currentState == Lifecycle.State.RESUMED && stillCurrent()
                    fun clear() {
                        val old = work
                        work = null
                        content = null
                        copyReview = null
                        failed = false
                        old?.cancel()
                    }
                    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { clear() }
                    DisposableEffect(view) {
                        val tree = view.viewTreeObserver
                        val listener = ViewTreeObserver.OnWindowFocusChangeListener { if (!it) clear() }
                        tree.addOnWindowFocusChangeListener(listener)
                        onDispose {
                            if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener)
                            clear()
                        }
                    }
                    val shown = content
                    val review = copyReview
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s(R.string.service_main_preview),Modifier.weight(1f),style = Section,color = Ink)
                        if (shown != null && shown.text.isNotEmpty()) IconButton(
                            enabled = review == null,
                            onClick = {
                                if (allowed() && content === shown && copyReview == null) {
                                    copyReview = UnitPreviewCopyReview(shown)
                                }
                            }
                        ) {
                            Glyph(R.drawable.ic_copy,description = s(R.string.service_preview_copy))
                        }
                    }
                    Text(s(R.string.service_preview_scope),style = Body,color = Muted)
                    if (review != null) {
                        Text(s(R.string.service_preview_copy_warning),style = Body,color = Muted)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton({ if (copyReview === review) copyReview = null }) {
                                Text(s(R.string.cancel_run))
                            }
                            TextButton({
                                if (copyReview === review) {
                                    copyReview = null
                                    review.confirm(content,allowed()) { displayed ->
                                        context.copySensitive(context.getString(R.string.service_main_preview),displayed)
                                    }?.let { copied ->
                                        Toast.makeText(context,if (copied) R.string.service_preview_copied
                                            else R.string.service_preview_copy_failed,Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }) { Text(s(R.string.copy)) }
                        }
                    }
                    TextButton(enabled = work == null,onClick = {
                        if (content != null) clear()
                        else if (work == null && allowed()) {
                            failed = false
                            val next = scope.launch(start = CoroutineStart.LAZY) {
                                val token = coroutineContext[Job]
                                try {
                                    if (!allowed()) return@launch
                                    val text = owner.unitMainFile(unit,path)
                                    if (isActive && work === token && allowed()) {
                                        if (text.length <= 16384) content = DisplayedUnitPreview(readableOutput(text))
                                        else failed = true
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    if (isActive && work === token && allowed()) failed = true
                                } finally {
                                    if (work === token) work = null
                                }
                            }
                            work = next
                            next.start()
                        }
                    }) {
                        Text(s(if (content == null) R.string.service_preview_open else R.string.service_preview_hide))
                    }
                    when {
                        work != null -> Text(s(R.string.service_loading),style = Body,color = Muted)
                        failed -> Text(s(R.string.service_preview_unavailable),style = Body,color = Muted)
                        else -> content?.let {
                            Text(it.text.ifEmpty { s(R.string.service_preview_empty) },style = Mono,color = Ink)
                        }
                    }
                }
            }
        }
    }
}
