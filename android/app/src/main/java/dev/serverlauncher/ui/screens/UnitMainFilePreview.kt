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
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.Glyph
import dev.serverlauncher.ui.kit.copySensitive
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*

internal val ordinaryService = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,246}\\.service")

internal fun mainUnitPreviewAllowed(user: Boolean, unit: String, path: String?) =
    !user && ordinaryService.matches(unit) &&
        (path == "/usr/lib/systemd/system/$unit" || path == "/lib/systemd/system/$unit")

@Composable
internal fun UnitMainFilePreview(
    a: Actions, user: Boolean, unit: String, path: String?, visit: Any, revision: Int,
    currentScope: () -> Boolean,
) = UnitFilePreview(a,user,unit,path,visit,revision,false,currentScope)

internal fun dropInPreviewAllowed(user: Boolean, unit: String, path: String?) =
    !user && ordinaryService.matches(unit) && path != null &&
        Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,249}\\.conf").matches(path.substringAfterLast('/')) &&
        listOf("/etc/systemd/system", "/usr/lib/systemd/system", "/lib/systemd/system").any {
            path.substringBeforeLast('/') == "$it/$unit.d"
        }

/** Explicit read only. The contents are scoped to this foreground Files visit and never saved. */
@Composable
internal fun UnitFilePreview(
    a: Actions, user: Boolean, unit: String, path: String?, visit: Any, revision: Int,
    dropIn: Boolean, currentScope: () -> Boolean,
) {
    if (a.covered || a.preview || a.deviceWorkspace) return
    val title = if (dropIn) R.string.service_drop_in_preview else R.string.service_main_preview
    val supported = if (dropIn) dropInPreviewAllowed(user,unit,path) else mainUnitPreviewAllowed(user,unit,path)
    Spacer(Modifier.height(12.dp))
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val owner = a.verifiedSession
            if (owner == null || path == null || !supported) {
                Text(s(title),style = Section,color = Ink)
                Text(s(R.string.service_preview_unsupported),style = Body,color = Muted)
            } else {
                val context = LocalContext.current
                val view = LocalView.current
                val lifecycle = LocalLifecycleOwner.current.lifecycle
                val vault by VaultLease.owners.state.collectAsState()
                val ticket = vault.id
                val latest by rememberUpdatedState(a)
                val stillCurrent by rememberUpdatedState(currentScope)
                key(a.workspace,owner,unit,path,visit,revision,view,lifecycle,ticket,dropIn) {
                    val scope = rememberCoroutineScope()
                    var work by remember { mutableStateOf<Job?>(null) }
                    var content by remember { mutableStateOf<DisplayedUnitPreview?>(null) }
                    var copyReview by remember { mutableStateOf<UnitPreviewCopyReview?>(null) }
                    var failed by remember { mutableStateOf(false) }
                    fun allowed() = !latest.covered && !latest.preview && !latest.deviceWorkspace &&
                        latest.workspace == a.workspace && latest.verifiedSession === owner && VaultLease.current(ticket) &&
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
                        Text(s(title),Modifier.weight(1f),style = Section,color = Ink)
                        if (!dropIn && shown != null && shown.text.isNotEmpty()) IconButton(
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
                    if (dropIn) Text(path,style = Mono,color = Ink)
                    Text(s(if (dropIn) R.string.service_drop_in_scope else R.string.service_preview_scope),style = Body,color = Muted)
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
                                    val text = if (dropIn) owner.unitDropInFile(unit,path) else owner.unitMainFile(unit,path)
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
                        Text(s(if (content != null) R.string.service_preview_hide
                            else if (dropIn) R.string.service_drop_in_read else R.string.service_preview_open))
                    }
                    when {
                        work != null -> Text(s(R.string.service_loading),style = Body,color = Muted)
                        failed -> Text(s(if (dropIn) R.string.service_drop_in_unavailable
                            else R.string.service_preview_unavailable),style = Body,color = Muted)
                        else -> content?.let {
                            Text(it.text.ifEmpty { s(R.string.service_preview_empty) },style = Mono,color = Ink)
                        }
                    }
                }
            }
        }
    }
}
