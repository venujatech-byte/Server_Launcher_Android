package dev.serverlauncher.ui.screens

import android.view.ViewTreeObserver
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.VaultLease
import dev.serverlauncher.data.childPath
import dev.serverlauncher.data.validDestination
import dev.serverlauncher.ui.kit.FieldRow
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.Session

/** Paste is an explicit, one-shot review against the exact open folder and session. */
@Composable
internal fun SftpPasteReview(
    state: FileWorkspace, owner: Session, endpoint: String, review: FilePasteReview,
    current: () -> Boolean, close: () -> Unit,
) {
    var name by remember(review) { mutableStateOf(review.file.entry.name) }
    val title = if (review.cut) R.string.file_move else R.string.file_copy
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val vault by VaultLease.owners.state.collectAsState()
    LaunchedEffect(vault) { if (!VaultLease.current(review.ticket)) close() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { close() }
    AlertDialog(onDismissRequest = close,properties = fileDialog,containerColor = SurfaceColor,
        title = { Text(s(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s(R.string.file_workspace,endpoint),style = Label,color = Ink)
                Text(childPath(review.file.folder,review.file.entry.name),style = Mono,color = Ink)
                FieldRow(s(R.string.file_name),name,last = true,onValue = { name = it })
                when {
                    !validDestination(review.folder,name) -> Text(s(R.string.file_invalid_destination),style = Body,color = Red)
                    review.folder == review.file.folder && name == review.file.entry.name ->
                        Text(s(R.string.file_choose_new),style = Body,color = Muted)
                    name in state.existing(review.folder) -> Text(s(R.string.file_exists),style = Body,color = Red)
                    else -> Text(s(R.string.file_destination_path,childPath(review.folder,name)),style = Mono,color = Ink)
                }
                Text(s(if (review.cut) R.string.file_move_help else R.string.file_copy_help),style = Body,color = Muted)
            }
        },
        dismissButton = { TextButton(close) { Text(s(R.string.back)) } },
        confirmButton = {
            // The confirmation owns a separate window, not the Explorer's window underneath.
            val view = LocalView.current
            var focused by remember(view) { mutableStateOf(view.hasWindowFocus()) }
            DisposableEffect(view) {
                val tree = view.viewTreeObserver
                var sawFocus = view.hasWindowFocus()
                focused = sawFocus
                val listener = ViewTreeObserver.OnWindowFocusChangeListener { value ->
                    focused = value
                    if (value) sawFocus = true else if (sawFocus) close()
                }
                tree.addOnWindowFocusChangeListener(listener)
                onDispose { if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener) }
            }
            fun ready() = current() && focused && view.isAttachedToWindow && view.hasWindowFocus() &&
                lifecycle.currentState == Lifecycle.State.RESUMED && state.canApprovePaste(owner,review,name)
            TextButton({ if (ready() && state.approvePaste(owner,review,name)) close() },
                enabled = ready()) { Text(s(R.string.file_confirm)) }
        })
}
