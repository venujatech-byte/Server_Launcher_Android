package dev.serverlauncher.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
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
    return rememberScopedPicker(a,FileScope.current(a),state.busy,{ state.error = it }) { choice,uris ->
        when (choice) {
            FileChoice.Folder -> try {
                val uri = uris.single()
                require(DocumentsContract.isTreeUri(uri))
                state.phone = PhoneGrant(uri,PhoneTrail.root(DocumentsContract.getTreeDocumentId(uri)))
                state.tab = 1
                state.error = 0
            } catch (_: RuntimeException) { state.error = R.string.file_provider_error }
            is FileChoice.Download -> state.returned { state.reviewDownload(choice.file,uris.single()) }
            is FileChoice.Upload -> state.returned { state.reviewUpload(choice.folder,uris) }
            is FileChoice.Identity, FileChoice.FramePng -> state.error = R.string.file_pick_expired
        }
    }
}

internal object CreateFramePng : CreateDocument("image/png") {
    override fun createIntent(context: Context, input: String) =
        super.createIntent(context,input).addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY,true)
}

/** Only register the requested contract. A callback cannot authorize a newer picker. */
@Composable
private fun rememberDocumentLaunch(gate: SftpHandoff, id: String, choice: FileChoice?): () -> Unit {
    when (choice) {
        null -> return {}
        is FileChoice.Upload -> {
            val picker = rememberLauncherForActivityResult(OpenMultipleDocuments()) { gate.receive(id,SftpPick.Documents,it) }
            return { picker.launch(arrayOf("*/*")) }
        }
        is FileChoice.Download -> {
            val picker = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) {
                gate.receive(id,SftpPick.Destination,listOfNotNull(it))
            }
            return { picker.launch(choice.file.entry.name) }
        }
        FileChoice.FramePng -> {
            val picker = rememberLauncherForActivityResult(CreateFramePng) {
                gate.receive(id,SftpPick.FramePng,listOfNotNull(it))
            }
            return { picker.launch("remote-frame.png") }
        }
        FileChoice.Folder -> {
            val picker = rememberLauncherForActivityResult(OpenDocumentTree()) { gate.receive(id,SftpPick.Folder,listOfNotNull(it)) }
            return { picker.launch(null) }
        }
        is FileChoice.Identity -> {
            val picker = rememberLauncherForActivityResult(OpenDocument()) { gate.receive(id,SftpPick.Identity,listOfNotNull(it)) }
            return { picker.launch(arrayOf("*/*")) }
        }
    }
}

@Composable
internal fun rememberScopedPicker(
    a: Actions, scope: FileScope, busy: Boolean, fail: (Int) -> Unit, review: (FileChoice,List<Uri>) -> Unit,
): (FileChoice) -> Unit {
    val activity = LocalActivity.current as ComponentActivity
    val access = LocalAccess.current
    val gate = remember(activity) { ViewModelProvider(activity)[SftpHandoff::class.java] }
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
        val pending = gate.current?.takeIf { it.id == id }
        val launch = rememberDocumentLaunch(gate,id,pending?.source)
        LaunchedEffect(scope,resumed,retired,a.covered,a.preview,busy,pending?.id,pending?.result) {
            if (!resumed || retired || a.covered) return@LaunchedEffect
            if (a.preview || pending?.id != id || pending.workspace != scope) {
                gate.clear(id)
                token = null
                if (gate.cancelled != id) fail(R.string.file_pick_expired)
                return@LaunchedEffect
            }
            if (pending.result == null) {
                gate.observe(activity.lifecycle,access?.challenge)
                if (!gate.start(id,scope)) return@LaunchedEffect
                try {
                    launch()
                    return@LaunchedEffect
                } catch (_: ActivityNotFoundException) { fail(R.string.file_pick_failed) }
                catch (_: SecurityException) { fail(R.string.file_provider_error) }
                gate.clear(id)
                token = null
                return@LaunchedEffect
            }
            val result = gate.consume(id,scope)
            token = null
            val uris = result?.result
            if (result == null || uris.isNullOrEmpty() || busy) {
                fail(R.string.file_pick_expired)
                return@LaunchedEffect
            }
            review(result.source,uris)
        }
    }

    return { choice ->
        if (!a.preview && resumed && !retired && !a.covered && !busy && token == null) {
            if (!scope.permits(choice)) fail(R.string.trust_needed)
            else token = gate.begin(scope,choice)
        }
    }
}
