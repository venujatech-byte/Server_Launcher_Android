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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import dev.serverlauncher.R
import dev.serverlauncher.data.LocalAccess
import dev.serverlauncher.data.PhoneTrail
import dev.serverlauncher.ui.nav.Actions

internal class ScopedPicker(
    val cancelLogin: (() -> Unit)?, val choosing: Boolean, val cancel: () -> Unit,
    private val launch: (FileChoice) -> Unit,
) {
    operator fun invoke(choice: FileChoice) = launch(choice)
}

internal val LocalPickerNavigation = staticCompositionLocalOf<NavController?> { null }

@Composable
internal fun rememberFilePicker(a: Actions, state: FileWorkspace): ScopedPicker {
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
            is FileChoice.Identity, FileChoice.FramePng, is FileChoice.RdpOfferPng -> state.error = R.string.file_pick_expired
        }
    }
}

private object OpenPasswordDocument : OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>) =
        super.createIntent(context,input).addCategory(Intent.CATEGORY_OPENABLE)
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
        is FileChoice.RdpOfferPng -> {
            val picker = rememberLauncherForActivityResult(PickRdpOfferPng) {
                gate.receive(id,SftpPick.RdpOfferPng,listOfNotNull(it))
            }
            return { picker.launch(Unit) }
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
            val contract = if (choice.method == IdentityFile.Password) OpenPasswordDocument else OpenDocument()
            val picker = rememberLauncherForActivityResult(contract) { gate.receive(id,SftpPick.Identity,listOfNotNull(it)) }
            return { picker.launch(arrayOf("*/*")) }
        }
    }
}

@Composable
internal fun rememberScopedPicker(
    a: Actions, scope: FileScope, busy: Boolean, fail: (Int) -> Unit, review: (FileChoice,List<Uri>) -> Unit,
): ScopedPicker {
    val activity = LocalActivity.current as ComponentActivity
    val access = LocalAccess.current
    val navigation = LocalPickerNavigation.current
    val entry = LocalLifecycleOwner.current as? NavBackStackEntry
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
        if (a.preferences.requiresLock && access?.challenge?.current != true) {
            retired = true
            gate.current?.takeIf { it.id == token && scope.needsLogin(it.source) }?.let { gate.clear(it.id) }
        }
    }
    LaunchedEffect(scope) {
        gate.current?.let { if (it.workspace != scope) gate.clear(it.id) }
    }
    val id = token
    var cancelLogin: (() -> Unit)? = null
    if (id != null) key(id) {
        val pending = gate.current?.takeIf { it.id == id }
        if (pending != null && navigation != null && entry != null) DisposableEffect(navigation,entry,id) {
            // Retirement is tied to navigation, not disposal during an unlock or rotation.
            val listener = NavController.OnDestinationChangedListener { controller, _, _ ->
                if (controller.currentBackStackEntry !== entry) gate.clear(id)
            }
            navigation.addOnDestinationChangedListener(listener)
            onDispose { navigation.removeOnDestinationChangedListener(listener) }
        }
        val launch = rememberDocumentLaunch(gate,id,pending?.source)
        val manual = pending != null && scope.needsLogin(pending.source)
        val transfer = pending?.source is FileChoice.Upload || pending?.source is FileChoice.Download
        val reconnect = manual || scope.unlock == true && transfer
        val session = if (reconnect) a.verifiedSession else null
        var recheck by remember { mutableStateOf(false) }
        if (manual) DisposableEffect(a.connection) {
            onDispose { gate.clear(id) }
        }
        if (reconnect && pending?.result != null && session == null) cancelLogin = {
            gate.clear(id)
            token = null
        }
        LaunchedEffect(scope,resumed,retired,a.covered,a.preview,busy,pending?.id,pending?.result,
            a.connection,session,recheck) {
            if (manual && (a.covered || a.preview || retired)) {
                gate.clear(id)
                token = null
                return@LaunchedEffect
            }
            if (!resumed || retired || a.covered) return@LaunchedEffect
            if (a.preview || pending?.id != id || pending.workspace != scope ||
                manual && pending.result != null && !gate.sameOwner(a.connection)) {
                gate.clear(id)
                token = null
                if (gate.cancelled != id) fail(R.string.file_pick_expired)
                return@LaunchedEffect
            }
            if (pending.result == null) {
                gate.observe(activity.lifecycle,access?.challenge,a.connection)
                if (!gate.start(id,scope,if (transfer) a.verifiedSession else null)) return@LaunchedEffect
                try {
                    launch()
                    return@LaunchedEffect
                } catch (_: ActivityNotFoundException) { fail(R.string.file_pick_failed) }
                catch (_: SecurityException) { fail(R.string.file_provider_error) }
                catch (e: IllegalStateException) {
                    if ((pending.source as? FileChoice.Identity)?.method != IdentityFile.Password) throw e
                    fail(R.string.file_pick_failed)
                }
                gate.clear(id)
                token = null
                return@LaunchedEffect
            }
            if (!recheck && (transfer || reconnect)) {
                if (transfer) gate.retireLaunchingTransfer(id,scope,a.connection)
                else a.connection?.close()
                recheck = true
                return@LaunchedEffect
            }
            if (reconnect && (session == null || a.verifiedSession !== session || FileScope.current(a) != scope))
                return@LaunchedEffect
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

    val latest by rememberUpdatedState(a)
    val cancel = { token?.let(gate::clear); token = null }
    return ScopedPicker(cancelLogin, token != null, cancel) { choice ->
        if (!a.preview && resumed && !retired && !a.covered && !busy && token == null) {
            if (latest.covered || latest.preview || scope != FileScope.current(latest) ||
                !scope.permits(choice) || scope.needsLogin(choice) && latest.verifiedSession == null) fail(R.string.trust_needed)
            else token = gate.begin(scope,choice)
        }
    }
}
