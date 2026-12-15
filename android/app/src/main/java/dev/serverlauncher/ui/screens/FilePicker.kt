package dev.serverlauncher.ui.screens

import android.content.ActivityNotFoundException
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.serverlauncher.R
import dev.serverlauncher.data.LocalAccess
import dev.serverlauncher.data.PhoneTrail
import dev.serverlauncher.ui.nav.Actions

@Composable
internal fun rememberFilePicker(a: Actions, state: FileWorkspace): (FileChoice) -> Unit {
    val activity = LocalActivity.current as ComponentActivity
    val access = LocalAccess.current
    val gate = remember(activity) { ViewModelProvider(activity)[SftpHandoff::class.java] }
    val scope = FileScope.current(a)
    // Only the opaque random ID enters Compose's saved state, never a URI or remote path.
    var token by rememberSaveable(a.workspace) { mutableStateOf<String?>(null) }
    var resumed by remember { mutableStateOf(false) }
    var retired by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (a.preferences.requiresLock && access?.challenge?.current != true) retired = true
    }
    LaunchedEffect(scope) {
        gate.current?.let { if (it.workspace != scope) gate.clear(it.id) }
    }
    val id = token
    if (id != null) key(id) {
        // A callback closes over this immutable id. Returning to a newer picker cannot authorize it.
        val choose = rememberLauncherForActivityResult(OpenMultipleDocuments()) { uris ->
            gate.receive(id,SftpPick.Documents,uris)
        }
        val save = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri ->
            gate.receive(id,SftpPick.Destination,listOfNotNull(uri))
        }
        val tree = rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
            gate.receive(id,SftpPick.Folder,listOfNotNull(uri))
        }
        val pending = gate.current
        LaunchedEffect(scope,resumed,retired,a.covered,pending?.id,pending?.result) {
            if (!resumed || retired || a.covered) return@LaunchedEffect
            if (a.preview || pending?.id != id || pending.workspace != scope) {
                gate.clear(id)
                token = null
                if (gate.cancelled != id) state.error = R.string.file_pick_expired
                return@LaunchedEffect
            }
            if (pending.result == null) {
                gate.observe(activity.lifecycle,access?.challenge)
                if (!gate.start(id,scope)) return@LaunchedEffect
                try {
                    when (val choice = pending.source) {
                        FileChoice.Folder -> tree.launch(null)
                        is FileChoice.Upload -> choose.launch(arrayOf("*/*"))
                        is FileChoice.Download -> save.launch(choice.file.entry.name)
                    }
                    return@LaunchedEffect
                } catch (_: ActivityNotFoundException) { state.error = R.string.file_pick_failed }
                catch (_: SecurityException) { state.error = R.string.file_provider_error }
                gate.clear(id)
                token = null
                return@LaunchedEffect
            }
            val result = gate.consume(id,scope)
            token = null
            val uris = result?.result
            if (result == null || uris.isNullOrEmpty() || state.busy) {
                state.error = R.string.file_pick_expired
                return@LaunchedEffect
            }
            when (val choice = result.source) {
                FileChoice.Folder -> try {
                    val uri = uris.single()
                    require(DocumentsContract.isTreeUri(uri))
                    state.phone = PhoneGrant(uri,PhoneTrail.root(DocumentsContract.getTreeDocumentId(uri)))
                    state.tab = 1
                    state.error = 0
                } catch (_: RuntimeException) { state.error = R.string.file_provider_error }
                is FileChoice.Download -> state.returned { state.reviewDownload(choice.file,uris.single()) }
                is FileChoice.Upload -> state.returned { state.reviewUpload(choice.folder,uris) }
            }
        }
    }

    return { choice ->
        if (!a.preview && resumed && !retired && !a.covered && !state.busy && token == null) {
            if (choice != FileChoice.Folder && !scope.verified()) state.error = R.string.trust_needed
            else token = gate.begin(scope,choice)
        }
    }
}
